package com.enginedoc.retrieval;

import com.enginedoc.dto.RetrievalResult;
import com.enginedoc.ingestion.CachingEmbeddingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    private final CachingEmbeddingService embeddings;
    private final OpenSearchVectorStore store;
    private final Reranker reranker;
    private final boolean hybridEnabled;
    private final boolean rerankEnabled;
    private final int rerankCandidates;

    public RetrievalService(CachingEmbeddingService embeddings,
                            OpenSearchVectorStore store,
                            Reranker reranker,
                            @Value("${enginedoc.retrieval.hybrid:true}") boolean hybridEnabled,
                            @Value("${enginedoc.retrieval.rerank:true}") boolean rerankEnabled,
                            @Value("${enginedoc.retrieval.rerank-candidates:20}") int rerankCandidates) {
        this.embeddings = embeddings;
        this.store = store;
        this.reranker = reranker;
        this.hybridEnabled = hybridEnabled;
        this.rerankEnabled = rerankEnabled;
        this.rerankCandidates = rerankCandidates;
    }

    public List<RetrievalResult> retrieve(String question, int topK) {
        float[] queryVector = embeddings.embed(question);

        // Over-fetch, then rerank down. The cross-encoder is the expensive part,
        // so it runs on the top ~20, never on the top 200.
        int fetch = rerankEnabled ? Math.max(topK, rerankCandidates) : topK;

        List<RetrievalResult> candidates = hybridEnabled
                ? store.hybridSearch(question, queryVector, fetch)
                : store.vectorSearch(queryVector, fetch);

        if (rerankEnabled && candidates.size() > 1) {
            candidates = reranker.rerank(question, candidates, topK);
        } else if (candidates.size() > topK) {
            candidates = candidates.subList(0, topK);
        }

        log.debug("Retrieved {} chunks for question (hybrid={}, rerank={})",
                candidates.size(), hybridEnabled, rerankEnabled);
        return candidates;
    }
}
