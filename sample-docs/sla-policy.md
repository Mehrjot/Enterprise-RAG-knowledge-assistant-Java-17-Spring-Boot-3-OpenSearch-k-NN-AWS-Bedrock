# Service Level Policy

## 1 Availability Target

The document ingestion service carries an availability target of 99.5 percent
measured monthly. The query path carries a stricter target of 99.9 percent,
reflecting that it is user-facing and synchronous.

## 2 Latency Targets

Query path p99 latency must remain under 3 seconds end to end. Because responses
stream, the metric that governs perceived responsiveness is time to first token,
targeted under 800 milliseconds.

Ingestion has no latency target. It is measured on throughput and on freshness:
an updated document must be queryable within one hour of the change.

## 3 Incident Escalation

A P1 incident is any complete loss of the query path or any data correctness
failure affecting answers returned to users. The escalation path for a P1
incident is: primary on-call engineer, then secondary on-call, then the service
owner, at 15 minute intervals without acknowledgement.

P2 covers degraded latency or partial ingestion failure and escalates to the
on-call engineer only.

Every P1 requires a written Correction of Errors document within five working
days, covering the timeline, the root cause established by five-whys analysis,
and the specific action items that prevent recurrence.

## 4 Graceful Degradation

If the vector store is unavailable, the service falls back to keyword-only
retrieval rather than failing the request outright. If the language model is
unavailable, the service returns the retrieved passages directly with a notice
that generation is degraded.
