package com.enginedoc.retrieval;

import com.enginedoc.dto.Chunk;
import com.enginedoc.dto.RetrievalResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Repository;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Vector store backed by the OpenSearch k-NN plugin.
 *
 * <h3>Why HNSW</h3>
 * Exact nearest-neighbour search is O(n) per query — fine at ten thousand
 * vectors, impossible at ten million. HNSW builds a layered proximity graph:
 * upper layers are sparse with long-range links, lower layers dense. A search
 * starts at the top, greedily walks toward the query, and drops a layer when it
 * can no longer improve — covering distance fast, then refining locally. Roughly
 * logarithmic rather than linear.
 *
 * <h3>Parameters, and what each costs</h3>
 * <ul>
 *   <li>{@code m} — connections per node. Higher means better recall and more
 *       memory, since the graph is held in RAM. 16 is a sane default.</li>
 *   <li>{@code ef_construction} — build-time candidate breadth. Higher gives a
 *       better graph at the cost of slower indexing. Paid once.</li>
 *   <li>{@code ef_search} — query-time candidate list. This is the live
 *       recall-versus-latency dial and the one worth tuning against a real
 *       evaluation set. Turn it down until recall starts to hurt, no further.</li>
 * </ul>
 *
 * <h3>Why hybrid search</h3>
 * Pure vector search misses exact lexical matches — error codes, API names,
 * version strings — because those carry little semantic signal. BM25 catches
 * them and misses paraphrase. Fusing both with reciprocal rank fusion covers
 * each other's blind spot without needing a tuned score-weighting, since RRF
 * operates on ranks rather than on scores that live in incomparable scales.
 */
@Repository
public class OpenSearchVectorStore {

    private static final Logger log = LoggerFactory.getLogger(OpenSearchVectorStore.class);

    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();

    private final String endpoint;
    private final String index;
    private final int dimensions;
    private final int m;
    private final int efConstruction;
    private final int efSearch;
    private final int rrfK;

    public OpenSearchVectorStore(
            @Value("${enginedoc.opensearch.endpoint:http://localhost:9200}") String endpoint,
            @Value("${enginedoc.opensearch.index:enginedoc-chunks}") String index,
            @Value("${enginedoc.embedding.dimensions:1536}") int dimensions,
            @Value("${enginedoc.opensearch.hnsw.m:16}") int m,
            @Value("${enginedoc.opensearch.hnsw.ef-construction:128}") int efConstruction,
            @Value("${enginedoc.opensearch.hnsw.ef-search:64}") int efSearch,
            @Value("${enginedoc.retrieval.rrf-k:60}") int rrfK) {
        this.endpoint = endpoint;
        this.index = index;
        this.dimensions = dimensions;
        this.m = m;
        this.efConstruction = efConstruction;
        this.efSearch = efSearch;
        this.rrfK = rrfK;
    }

    /** Creates the index with an explicit k-NN mapping. Idempotent. */
    public void ensureIndex() {
        try {
            rest.exchange(endpoint + "/" + index, HttpMethod.HEAD,
                    new HttpEntity<>(jsonHeaders()), String.class);
            log.info("Index {} already exists", index);
            return;
        } catch (Exception ignored) {
            // 404 — fall through and create.
        }

        String body = """
            {
              "settings": {
                "index": {
                  "knn": true,
                  "knn.algo_param.ef_search": %d,
                  "number_of_shards": 1,
                  "number_of_replicas": 0
                }
              },
              "mappings": {
                "properties": {
                  "embedding": {
                    "type": "knn_vector",
                    "dimension": %d,
                    "method": {
                      "name": "hnsw",
                      "space_type": "cosinesimil",
                      "engine": "lucene",
                      "parameters": { "m": %d, "ef_construction": %d }
                    }
                  },
                  "text":        { "type": "text", "analyzer": "standard" },
                  "documentId":  { "type": "keyword" },
                  "sourceUri":   { "type": "keyword" },
                  "section":     { "type": "text", "fields": { "raw": { "type": "keyword" } } },
                  "pageNumber":  { "type": "integer" },
                  "ordinal":     { "type": "integer" },
                  "contentHash": { "type": "keyword" }
                }
              }
            }
            """.formatted(efSearch, dimensions, m, efConstruction);

        rest.exchange(endpoint + "/" + index, HttpMethod.PUT,
                new HttpEntity<>(body, jsonHeaders()), String.class);
        log.info("Created index {} — dims={} m={} ef_construction={} ef_search={}",
                index, dimensions, m, efConstruction, efSearch);
    }

    /** Bulk index. Uses the chunk id as the document id, so re-ingest upserts rather than duplicates. */
    public int indexChunks(List<Chunk> chunks) {
        if (chunks.isEmpty()) return 0;
        StringBuilder bulk = new StringBuilder();
        try {
            for (Chunk c : chunks) {
                bulk.append(mapper.writeValueAsString(
                        Map.of("index", Map.of("_index", index, "_id", c.id())))).append('\n');

                Map<String, Object> doc = new LinkedHashMap<>();
                doc.put("embedding", c.embedding());
                doc.put("text", c.text());
                doc.put("documentId", c.documentId());
                doc.put("sourceUri", c.sourceUri());
                doc.put("section", c.section());
                doc.put("pageNumber", c.pageNumber());
                doc.put("ordinal", c.ordinal());
                doc.put("contentHash", c.contentHash());
                bulk.append(mapper.writeValueAsString(doc)).append('\n');
            }
            String resp = rest.postForObject(endpoint + "/_bulk",
                    new HttpEntity<>(bulk.toString(), ndjsonHeaders()), String.class);
            JsonNode root = mapper.readTree(resp);
            if (root.path("errors").asBoolean()) {
                log.error("Bulk index reported errors for index {}", index);
            }
            log.info("Indexed {} chunks into {}", chunks.size(), index);
            return chunks.size();
        } catch (Exception e) {
            throw new VectorStoreException("Bulk index failed", e);
        }
    }

    /** Pure k-NN search. */
    public List<RetrievalResult> vectorSearch(float[] queryVector, int k) {
        try {
            ObjectNode query = mapper.createObjectNode();
            query.put("size", k);
            ObjectNode knn = query.putObject("query").putObject("knn").putObject("embedding");
            ArrayNode vec = knn.putArray("vector");
            for (float f : queryVector) vec.add(f);
            knn.put("k", k);

            String resp = rest.postForObject(endpoint + "/" + index + "/_search",
                    new HttpEntity<>(query.toString(), jsonHeaders()), String.class);
            return parseHits(resp, "vector");
        } catch (Exception e) {
            throw new VectorStoreException("Vector search failed", e);
        }
    }

    /** BM25 lexical search — the half that catches exact terms. */
    public List<RetrievalResult> keywordSearch(String queryText, int k) {
        try {
            String body = mapper.writeValueAsString(Map.of(
                    "size", k,
                    "query", Map.of("match", Map.of("text", Map.of(
                            "query", queryText, "operator", "or")))));
            String resp = rest.postForObject(endpoint + "/" + index + "/_search",
                    new HttpEntity<>(body, jsonHeaders()), String.class);
            return parseHits(resp, "keyword");
        } catch (Exception e) {
            throw new VectorStoreException("Keyword search failed", e);
        }
    }

    /**
     * Hybrid retrieval via reciprocal rank fusion.
     *
     * <p>RRF scores each document as the sum of {@code 1 / (k + rank)} across both
     * result lists. Working on ranks rather than raw scores is the point: BM25
     * scores and cosine similarities live on completely different scales, so any
     * weighted score blend needs per-corpus tuning that RRF avoids entirely.
     * The constant {@code k} (default 60) damps the influence of top ranks so a
     * single list cannot dominate the fusion.
     */
    public List<RetrievalResult> hybridSearch(String queryText, float[] queryVector, int k) {
        List<RetrievalResult> dense = vectorSearch(queryVector, k * 2);
        List<RetrievalResult> lexical = keywordSearch(queryText, k * 2);

        Map<String, Double> fused = new LinkedHashMap<>();
        Map<String, Chunk> byId = new LinkedHashMap<>();

        for (int i = 0; i < dense.size(); i++) {
            RetrievalResult r = dense.get(i);
            fused.merge(r.chunk().id(), 1.0 / (rrfK + i + 1), Double::sum);
            byId.put(r.chunk().id(), r.chunk());
        }
        for (int i = 0; i < lexical.size(); i++) {
            RetrievalResult r = lexical.get(i);
            fused.merge(r.chunk().id(), 1.0 / (rrfK + i + 1), Double::sum);
            byId.putIfAbsent(r.chunk().id(), r.chunk());
        }

        return fused.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(k)
                .map(e -> RetrievalResult.of(byId.get(e.getKey()), e.getValue(), "hybrid"))
                .toList();
    }

    private List<RetrievalResult> parseHits(String response, String matchType) throws Exception {
        JsonNode hits = mapper.readTree(response).path("hits").path("hits");
        List<RetrievalResult> out = new ArrayList<>();
        for (JsonNode hit : hits) {
            JsonNode src = hit.path("_source");
            Chunk c = new Chunk(
                    hit.path("_id").asText(),
                    src.path("documentId").asText(),
                    src.path("sourceUri").asText(),
                    src.path("section").asText(),
                    src.path("pageNumber").asInt(),
                    src.path("ordinal").asInt(),
                    src.path("text").asText(),
                    src.path("contentHash").asText(),
                    null,
                    Map.of()
            );
            out.add(RetrievalResult.of(c, hit.path("_score").asDouble(), matchType));
        }
        return out;
    }

    public void deleteIndex() {
        try {
            rest.exchange(endpoint + "/" + index, HttpMethod.DELETE,
                    new HttpEntity<>(jsonHeaders()), String.class);
        } catch (Exception e) {
            log.warn("Delete index {} failed (may not exist)", index);
        }
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }

    private HttpHeaders ndjsonHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.parseMediaType("application/x-ndjson"));
        return h;
    }

    public static class VectorStoreException extends RuntimeException {
        public VectorStoreException(String m, Throwable c) { super(m, c); }
    }
}
