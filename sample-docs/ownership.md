# Service Ownership

## 1 Component Ownership

The Platform team owns the embedding cache, the vector index configuration, and
the ingestion pipeline. The Platform team is also the escalation point for HNSW
parameter changes.

The Applications team owns the prompt templates, the guardrail thresholds, and
the golden evaluation set.

## 2 Data Retention

Conversation memory is retained for 30 days from the last turn in a session,
after which it is deleted automatically by a time-to-live attribute on the
DynamoDB table.

Dead-letter queue entries are retained for 14 days.

Evaluation reports are retained indefinitely, because comparing a regression
against historical baselines requires the history.

## 3 Access Control

Access control is enforced at retrieval time, never at generation time. A chunk
the caller is not entitled to see must never enter the model's context, because
the model cannot be relied upon to withhold information it has been given.

Session memory is scoped strictly by session identifier. Context must never leak
between sessions.
