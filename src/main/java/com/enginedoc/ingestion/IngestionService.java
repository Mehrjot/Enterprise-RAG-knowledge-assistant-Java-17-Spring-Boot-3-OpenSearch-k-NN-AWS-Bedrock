package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;
import com.enginedoc.dto.ParsedDocument;
import com.enginedoc.guardrail.InjectionDetector;
import com.enginedoc.retrieval.OpenSearchVectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Orchestrates the asynchronous ingestion path:
 * list -> read -> parse -> chunk -> scan -> embed (cached) -> index.
 *
 * <p>Kept deliberately separate from the query path. The two have nothing in
 * common operationally: ingestion is throughput-bound, batch-shaped and tolerant
 * of seconds; query is latency-critical and user-facing. Coupling them means one
 * set of scaling decisions serving two incompatible workloads.
 */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final DocumentStore store;
    private final DocumentParser parser;
    private final RecursiveChunker chunker;
    private final CachingEmbeddingService embeddings;
    private final OpenSearchVectorStore vectorStore;
    private final InjectionDetector injectionDetector;

    public IngestionService(DocumentStore store,
                            DocumentParser parser,
                            RecursiveChunker chunker,
                            CachingEmbeddingService embeddings,
                            OpenSearchVectorStore vectorStore,
                            InjectionDetector injectionDetector) {
        this.store = store;
        this.parser = parser;
        this.chunker = chunker;
        this.embeddings = embeddings;
        this.vectorStore = vectorStore;
        this.injectionDetector = injectionDetector;
    }

    public IngestionReport ingestAll() {
        long start = System.currentTimeMillis();
        vectorStore.ensureIndex();

        List<String> keys = store.listKeys();
        int totalChunks = 0, flagged = 0, failed = 0;
        List<String> failures = new ArrayList<>();

        for (String key : keys) {
            try {
                totalChunks += ingestOne(key).chunksIndexed();
            } catch (Exception e) {
                failed++;
                failures.add(key + ": " + e.getMessage());
                // A poison document must not stall the batch — record and continue.
                log.error("Ingestion failed for {} — continuing", key, e);
            }
        }

        long elapsed = System.currentTimeMillis() - start;
        IngestionReport report = new IngestionReport(
                keys.size(), totalChunks, flagged, failed, failures,
                embeddings.hitCount(), embeddings.missCount(),
                embeddings.hitRate(), elapsed);
        log.info("Ingestion complete: {}", report);
        return report;
    }

    public IngestionReport ingestOne(String key) {
        long start = System.currentTimeMillis();
        byte[] content = store.read(key);
        String uri = store.uriFor(key);
        String documentId = key.replaceAll("[^A-Za-z0-9._-]", "_");

        ParsedDocument parsed = parser.parse(uri, content, documentId);
        List<Chunk> chunks = chunker.chunk(parsed);

        int flagged = 0;
        for (Chunk c : chunks) {
            if (injectionDetector.scan(c.text(), uri).suspicious()) flagged++;
        }

        List<Chunk> embedded = embeddings.embedChunks(chunks);
        int indexed = vectorStore.indexChunks(embedded);

        return new IngestionReport(1, indexed, flagged, 0, List.of(),
                embeddings.hitCount(), embeddings.missCount(),
                embeddings.hitRate(), System.currentTimeMillis() - start);
    }

    public record IngestionReport(
            int documentsProcessed,
            int chunksIndexed,
            int injectionFlags,
            int failures,
            List<String> failureDetails,
            long embeddingCacheHits,
            long embeddingCacheMisses,
            double embeddingCacheHitRate,
            long elapsedMs
    ) {
        @Override public String toString() {
            return String.format(
                    "%d docs, %d chunks, %d flagged, %d failed, cache %.1f%% (%d hit / %d miss), %dms",
                    documentsProcessed, chunksIndexed, injectionFlags, failures,
                    embeddingCacheHitRate * 100, embeddingCacheHits, embeddingCacheMisses, elapsedMs);
        }
    }
}
