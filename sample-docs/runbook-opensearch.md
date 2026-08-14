# OpenSearch Operations Runbook

## 1 Index Configuration

The chunk index uses the k-NN plugin with an HNSW graph. Vectors are 1536
dimensional and L2 normalised, so cosine similarity and dot product produce
identical rankings.

## 2 HNSW Parameters

The graph connectivity parameter m is set to 16. Higher values improve recall
and increase memory, since the entire graph is held in RAM.

The ef_construction parameter is set to 128. This controls build-time candidate
breadth and is paid once at index time.

The ef_search parameter is configured to 64. This is the query-time candidate
list size and is the live recall versus latency dial. Tune it downward until
recall begins to degrade on the golden set, and no further.

## 3 Credential Rotation

To rotate the OpenSearch credentials, first create the new user in the security
plugin, then update the secret in Secrets Manager, then perform a rolling restart
of the service. Do not rotate and restart simultaneously; the rolling restart
must observe the new secret already in place.

Verify by checking that the health endpoint reports green before removing the
previous credentials.

## 4 Reindexing

A change to the embedding model requires a full reindex, because old and new
vectors occupy different spaces and cannot be compared. Build the new index
alongside the old one and switch the alias atomically.
