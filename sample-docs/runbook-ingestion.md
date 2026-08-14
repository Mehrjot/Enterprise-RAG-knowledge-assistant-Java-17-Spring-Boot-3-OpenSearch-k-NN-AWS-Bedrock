# Ingestion Pipeline Runbook

## 1 Overview

The ingestion pipeline reads documents from object storage, parses them into
structural blocks, chunks them, embeds the chunks, and indexes the resulting
vectors into OpenSearch. It runs asynchronously and is throughput-bound rather
than latency-bound.

## 2 Retry Policy

The pipeline retries transient failures with exponential backoff and full jitter.
The maximum retry count is four attempts after the initial call, giving five
total attempts. Backoff begins at 200 milliseconds and doubles each attempt,
capped at 8 seconds.

Retries apply only to transient error classes: HTTP 429 rate limiting, HTTP 5xx
server errors, and socket timeouts. A malformed payload returning HTTP 400 is
classified terminal and fails immediately, because the same request will fail
identically on every subsequent attempt.

## 3 Validation Failures

When a chunk fails validation during ingestion, it is routed to the dead-letter
queue with the full document context preserved. The batch continues processing.
A poison document must never stall the pipeline for the whole corpus.

Dead-letter entries are retained for 14 days and are reviewed weekly.

## 4 Embedding Cache

Chunks are keyed by SHA-256 of their text content, prefixed with the embedding
model identifier. Unchanged chunks are never re-embedded. Typical cache hit rate
on a nightly re-sync exceeds 90 percent, which makes re-ingestion cost
proportional to what actually changed rather than to corpus size.

Changing the embedding model invalidates the cache by design, because vectors
from different models are not comparable.
