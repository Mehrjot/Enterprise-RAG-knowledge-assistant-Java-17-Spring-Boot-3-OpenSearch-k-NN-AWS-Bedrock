# EngineDoc

**Enterprise RAG knowledge assistant.** A Java 17 / Spring Boot service that answers questions over enterprise documents using retrieval-augmented generation, with guardrails that make it fail visibly rather than invisibly.

Runs entirely offline with Docker Compose — no AWS account or API key needed to see it work.

```bash
git clone https://github.com/<you>/enginedoc.git
cd enginedoc
./scripts.sh demo
```

---

## What it does

Documents in object storage go in. Grounded, cited answers come out. When the documents don't contain the answer, it says so instead of inventing one.

```
INGESTION (async, throughput-bound)        QUERY (sync, latency-critical)
──────────────────────────────────         ──────────────────────────────
S3 / local dir                             POST /api/v1/ask
   ↓                                          ↓
DocumentParser    structural blocks        embed question
   ↓                                          ↓
RecursiveChunker  section-aware            hybrid retrieve  (BM25 + k-NN, RRF)
   ↓                                          ↓
InjectionDetector scan                     Reranker         (top 20 → top 8)
   ↓                                          ↓
EmbeddingService  ← content-hash cache     RelevanceGate    ← refuses here
   ↓                                          ↓
OpenSearch k-NN   HNSW index               PromptBuilder    fenced, cited
                                              ↓
                                           LLM → answer + citations
```

The two paths are deliberately separate. Ingestion is batch-shaped and tolerant of seconds; query is user-facing and latency-bound. Coupling them means one set of scaling decisions serving two incompatible workloads.

---

## The design decisions worth defending

### Structure-aware chunking, not fixed-size

A fixed window cuts mid-sentence and mid-table. The resulting embedding represents a fragment with no standalone meaning — and because a chunk is retrieved *alone*, that fragment is what the model sees.

`RecursiveChunker` never merges across a heading, never splits a table, packs paragraphs to a token budget, and carries 12.5% overlap so a sentence spanning a boundary appears complete in at least one chunk. Every chunk is prefixed with its section path, which gives the embedding hierarchical context a bare paragraph lacks.

> **Bug found during development:** the minimum-size filter was silently dropping short-but-complete sections. Content vanished from the index with nothing in the logs — the worst failure mode in an ingestion pipeline, because nothing downstream can detect a chunk that was never created. Fixed to only drop a fragment when its section is already represented. See `RecursiveChunkerTest`.

### Content-hash embedding cache

Chunks are keyed on `modelId + ":" + sha256(text)`. Enterprise corpora are re-ingested constantly but the overwhelming majority of chunks are byte-identical between runs, so re-ingestion cost becomes proportional to *what changed* rather than to corpus size.

The model id is in the key deliberately: embeddings from different models are not comparable, so a model upgrade must produce a cache miss rather than silently returning vectors from the old space.

### Hybrid retrieval fused by RRF

Pure vector search misses exact lexical matches — error codes, API names, version strings — because those carry little semantic signal. BM25 catches them and misses paraphrase.

Reciprocal rank fusion combines both on **rank** rather than score. That matters: BM25 scores and cosine similarities live on incomparable scales, so any weighted score blend needs per-corpus tuning that RRF avoids entirely.

### The relevance gate runs *before* generation

The most damaging RAG failure is retrieval returning nothing useful and the model answering anyway from parametric knowledge — in the same confident register it uses when it's right. A wrong answer that looks authoritative is worse than no answer, because it costs you trust in every correct answer alongside it.

Gating on retrieval evidence is cheaper and more reliable than filtering after the fact, which still burns a full LLM call and still risks the answer escaping an imperfect filter.

This is a real trade-off, not a free win. Tune `min-top-score` against the eval harness and watch **both** rates — a system that never hallucinates because it always refuses is not a working system.

### Retries with exponential backoff **and** jitter

A fixed-interval retry is an amplifier, not a recovery mechanism. Under a rate-limit event every failing caller retries on the same schedule, generating maximum load against a dependency that's already struggling.

Backoff spreads attempts over time; jitter de-synchronises callers that failed simultaneously. Without jitter, backoff still leaves every client retrying in lockstep, just at widening intervals.

Retryable and terminal errors are separated: a 400 from a malformed payload fails immediately, because the same request will fail identically on every attempt.

### HNSW parameters, and what each costs

| Parameter | Default | Trade-off |
|---|---|---|
| `m` | 16 | Connections per node. Higher = better recall, more RAM (the graph is held in memory). |
| `ef_construction` | 128 | Build-time breadth. Higher = better graph, slower indexing. Paid once. |
| `ef_search` | 64 | Query-time candidate list. **The live recall-vs-latency dial.** Turn down until recall hurts, no further. |

Vectors are L2-normalised, so cosine similarity and dot product produce identical rankings.

### Prompt injection defence is layered

The RAG-specific threat: an attacker doesn't need your system prompt. They need to get text into a document you'll later retrieve.

Four layers, none complete alone — retrieved content is fenced and explicitly labelled untrusted data; delimiters are escaped so text can't break out of its block; `InjectionDetector` flags instruction-shaped content at ingestion; and **access control is enforced at retrieval, never at generation**, because the model can't be relied on to withhold information it has been given.

---

## Running it

### Offline (no credentials)

```bash
./scripts.sh up        # OpenSearch + app
./scripts.sh ingest    # index sample-docs/
./scripts.sh ask "What is the maximum retry count?"
./scripts.sh eval      # golden set metrics
```

In offline mode the embedding and LLM providers are deterministic local stubs. The **full pipeline is exercised** — index mapping, k-NN query path, fusion, gating, citation — but similarity is not semantic. **Never quote retrieval-quality numbers from local mode.** They're noise.

### With Bedrock (real quality numbers)

```bash
export EMBEDDING_MODE=bedrock
export LLM_MODE=bedrock
export BEDROCK_ENDPOINT=https://bedrock-runtime.ap-south-1.amazonaws.com
export AWS_REGION=ap-south-1
docker compose up -d --build
./scripts.sh ingest && ./scripts.sh eval
```

---

## Measuring it

`EvaluationHarness` exists so the numbers you quote are real. Run it, read the report, quote the report.

```bash
./scripts.sh eval 8
```

| Metric | What it tells you |
|---|---|
| `recallAtK` | Is the correct chunk in the top k at all? Sets the ceiling — generation can't recover what retrieval never returned. |
| `meanReciprocalRank` | Is it ranked *well*, not merely present? Position matters; the model attends unevenly across context. |
| `faithfulness` | Is every claim supported by retrieved context? The hallucination measurement. |
| `falseRefusalRate` | Refusals on **answerable** questions. Tracking only faithfulness would hide a gate that's too tight. |
| `adversarialRefusalRate` | Refusals on out-of-corpus questions. Higher is better. |
| `p50` / `p99LatencyMs` | Whether it's usable at all. |

Retrieval and generation are scored **separately** — fused into one number, a regression is unlocalisable, and the two have completely different fixes.

> The faithfulness implementation here is a lexical-overlap approximation: crude but directionally honest, since a hallucinated answer introduces vocabulary the context doesn't contain. Production should use claim-level LLM-as-judge entailment (what RAGAS does). **Say that if asked — don't overclaim what it measures.**

---

## API

| Method | Path | |
|---|---|---|
| `POST` | `/api/v1/ask` | `{"question": "...", "sessionId": "...", "topK": 8}` |
| `POST` | `/api/v1/ingest` | Index everything in the configured store |
| `POST` | `/api/v1/ingest/{key}` | Index one document |
| `DELETE` | `/api/v1/ingest/index` | Drop and recreate the index |
| `POST` | `/api/v1/eval/run?topK=8` | Run the golden set |
| `GET` | `/api/v1/sessions/{id}/history` | Conversation history |
| `DELETE` | `/api/v1/sessions/{id}` | Clear a session |
| `GET` | `/actuator/health` · `/swagger-ui.html` | Health · API docs |

A refusal is a `200` with `grounded: false` and a `refusalReason` — not an error. Refusing correctly is the system working.

---

## Testing

```bash
./scripts.sh test
```

Tests target the components carrying the design decisions: chunk-boundary integrity, table preservation, overlap, cache hit behaviour and model-scoped keys, gate thresholds, injection signatures against false positives, and rerank ordering.

---

## Known limitations

Stated plainly, because an interviewer will find them and it's better to have named them first.

- **Reranker is lexical**, not a cross-encoder. The pipeline stage is real and measurable; the scoring is an approximation. Swap in Bedrock Rerank — the interface doesn't change.
- **Faithfulness is lexical overlap**, not claim-level entailment.
- **Memory is in-process.** DynamoDB partition-key design is documented in `ConversationMemory` but the persistence layer isn't wired.
- **Single-node OpenSearch**, no replicas. Fine for development, not a production topology.
- **`min-top-score` default is unvalidated.** It must be tuned against a real corpus with real embeddings. The value in `application.yml` is a starting point, not a result.

---

## Stack

Java 17 · Spring Boot 3.2 · OpenSearch 2.13 (k-NN / HNSW) · AWS SDK v2 (S3, DynamoDB) · Amazon Bedrock · PDFBox · Docker · JUnit 5 · Mockito
