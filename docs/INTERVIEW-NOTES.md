# Interview notes

Questions an Amazon interviewer will actually ask about this project, and where the answer lives.

## Chunking

**"What chunk size and overlap, and how did you choose them?"**
512 tokens, 64 overlap (12.5%). The honest answer: these are starting points from `application.yml`, and the correct answer is that they must be tuned against `EvaluationHarness` on a real corpus. Do not claim they were derived empirically unless you have run the sweep.

**"Why not fixed-size chunking?"**
A fixed window cuts mid-sentence and mid-table, producing embeddings of fragments with no standalone meaning. Since a chunk is retrieved alone, that fragment is what the model sees. Retrieval failures cluster on documents with headings and tables — exactly where fixed-size splitting cuts.

**"What went wrong when you built it?"**
The minimum-size filter silently dropped short-but-complete sections. Content vanished from the index with nothing in the logs. This is the worst failure mode in ingestion because nothing downstream can detect a chunk that was never created — a retrieval miss looks identical to a question the corpus doesn't answer. Fixed to only drop a fragment when its section is already represented. This is a genuine Dive Deep / Earn Trust story.

## Retrieval

**"How is the k-NN index configured?"**
HNSW, `m=16`, `ef_construction=128`, `ef_search=64`, cosine, 1536 dims, Lucene engine. Know what each costs — see the README table.

**"Why HNSW over IVF or exact search?"**
Exact is O(n) per query. HNSW is a layered proximity graph, roughly logarithmic. IVF uses less memory but generally worse recall at the same latency; HNSW holds the graph in RAM, which is its real cost.

**"Why hybrid search?"**
Pure vector misses exact lexical matches — error codes, API names, version strings. BM25 catches those and misses paraphrase.

**"Why RRF instead of weighting the scores?"**
BM25 scores and cosine similarities live on incomparable scales. A weighted blend needs per-corpus tuning; RRF operates on rank and avoids it entirely. `k=60` damps top-rank influence so one list can't dominate.

## Guardrails

**"What threshold, and what's the false-refusal rate?"**
The threshold is in `application.yml` and is explicitly unvalidated. Say so. Then say what you'd do: sweep it against the golden set and pick the operating point from the precision-recall trade-off, watching false-refusal and adversarial-refusal together.

**"How do you handle prompt injection in the retrieved documents?"**
Four layers: structural fencing with an explicit untrusted-data instruction, delimiter escaping, signature detection at ingestion, and access control at retrieval rather than generation. State clearly that none is complete alone — pattern matching in particular is not a defence, it's a signal.

**"Why gate before generation rather than filtering after?"**
Post-filtering still burns the full LLM call in latency and cost, and still risks escape through an imperfect filter. Retrieval evidence is available before the call is made.

## Reliability

**"Why jitter? What does it prevent?"**
Backoff alone leaves every client that failed simultaneously retrying in lockstep, just at widening intervals. Jitter de-synchronises them. Without it, a rate-limit event produces a retry storm — the recovery mechanism becomes a load-generating mechanism.

**"Which errors are terminal?"**
4xx other than 429. A malformed payload fails identically on every attempt, so retrying burns latency budget to fix nothing.

## Data

**"What's your DynamoDB partition key and why?"**
`sessionId` partition, `timestamp` sort. Sessions are naturally high-cardinality so traffic spreads evenly. Keying on `userId` or a date bucket would create hot partitions. Be honest that persistence isn't wired — the design is documented, the implementation is in-process.

## Cost

**"How would you cut cost?"**
Content-hash embedding cache is the largest single saving. Then: semantic caching on queries, difficulty-based model routing, and context trimming — sending more chunks than needed is paying per token for dilution.

## The question to be ready for

**"What would you do differently?"**
Have a real answer. Candidates: swap the lexical reranker for a real cross-encoder; move faithfulness to claim-level entailment; wire DynamoDB persistence; validate the gate threshold empirically rather than shipping a guess. Naming your own limitations before the interviewer does is the strongest Earn Trust signal available.
