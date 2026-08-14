# Architecture

## Component responsibilities

| Component | Responsibility | Key decision |
|---|---|---|
| `DocumentParser` | Bytes → structural blocks | Block type is explicit, not inferred later. Parse failures are silent and poison everything downstream. |
| `RecursiveChunker` | Blocks → retrievable chunks | Never merges across headings, never splits tables. Highest-leverage component in the system. |
| `CachingEmbeddingService` | Content-hash cache decorator | Key includes model id, so a model change invalidates rather than silently mixing vector spaces. |
| `EmbeddingProvider` | Bedrock Titan or offline stub | L2-normalises so cosine and dot product rank identically. |
| `OpenSearchVectorStore` | HNSW index, hybrid search | RRF fuses on rank, avoiding per-corpus score-weight tuning. |
| `Reranker` | Cross-encoder shortlist scoring | Runs on top 20, never top 200. Blends retrieval signal rather than discarding it. |
| `RelevanceGate` | Pre-generation refusal | Deterministic. The model cannot be relied on to constrain the model. |
| `InjectionDetector` | Instruction-shaped text in documents | One layer of four. Not presented as complete. |
| `PromptBuilder` | Fenced, cited prompt assembly | Retrieved content labelled untrusted data, never instruction. |
| `ConversationMemory` | Session-scoped history | Bounded window. Unbounded history inflates cost and overruns context. |
| `EvaluationHarness` | Golden-set metrics | Retrieval and generation scored separately so regressions are localisable. |

## Request lifecycle: POST /api/v1/ask

1. **Embed the question.** Cache is consulted — repeated questions across a user population hit frequently.
2. **Hybrid retrieve.** k-NN over HNSW and BM25 run against the index; results fused by reciprocal rank fusion at `k=60`.
3. **Rerank.** Top 20 candidates scored pairwise, truncated to `topK`.
4. **Gate.** If top score < `min-top-score`, return a refusal. No LLM call is made — cheaper and more reliable than post-filtering.
5. **Assemble prompt.** Context fenced in `<context>`, each block tagged `[S1]…[Sn]` with source, section and page. Delimiters escaped.
6. **Generate.** Retries on 429/5xx/timeout with exponential backoff plus full jitter; 4xx fails immediately as terminal.
7. **Verify.** If the model emits `INSUFFICIENT_CONTEXT`, honour it rather than passing through a hedged non-answer.
8. **Cite and persist.** Citations attached; turn appended to session memory.

## Failure modes and responses

| Failure | Response |
|---|---|
| Vector store unreachable | `503 RETRIEVAL_UNAVAILABLE`. Documented fallback: keyword-only retrieval. |
| LLM unreachable after retries | `502 GENERATION_FAILED`. |
| Retrieval returns nothing relevant | `200` with `grounded: false`. A refusal is the system working. |
| Poison document during batch ingest | Logged, counted, batch continues. One bad document must not stall the corpus. |
| Malformed request | `400 VALIDATION_FAILED` with the offending field. |

## Scaling notes

**Ingestion** is throughput-bound and horizontally scalable — the cache is the shared bottleneck and should move to Redis or ElastiCache when it outgrows one process.

**Query** is latency-bound. `ef_search` is the primary tuning dial. The reranker is the most expensive stage and is the first thing to cut under load.

**Hot partition risk** sits on a heavily-queried popular document. Chunk ids are `documentId#ordinal`, so a single document's chunks co-locate; sharding by chunk id rather than document id spreads this.

**Embedding model drift** requires a full reindex — old and new vectors occupy different spaces and cannot be compared. Build alongside, switch the alias atomically.
