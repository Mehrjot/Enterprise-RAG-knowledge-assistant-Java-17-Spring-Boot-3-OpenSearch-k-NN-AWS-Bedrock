package com.enginedoc.retrieval;

import com.enginedoc.dto.RetrievalResult;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Reranks candidates by scoring the query and chunk jointly.
 *
 * <p>The distinction that matters: the retriever is a bi-encoder — query and
 * document are embedded independently, which is what allows a precomputed index
 * and therefore fast search. A reranker is a cross-encoder — it processes the
 * pair together, so it sees interaction between the two and is substantially more
 * accurate. The cost is that it cannot be precomputed, which is exactly why it
 * runs on a shortlist rather than the corpus.
 *
 * <p>This implementation is a lexical-overlap approximation, so the pipeline
 * stage is real and measurable without a model dependency. Swap the scoring for
 * a Bedrock Rerank or cross-encoder call in production — the interface does not
 * change.
 */
@Component
public class Reranker {

    public List<RetrievalResult> rerank(String query, List<RetrievalResult> candidates, int topK) {
        Set<String> queryTerms = terms(query);

        return candidates.stream()
                .map(r -> RetrievalResult.of(r.chunk(),
                        combined(r.score(), overlap(queryTerms, terms(r.chunk().text()))),
                        "reranked"))
                .sorted((a, b) -> Double.compare(b.score(), a.score()))
                .limit(topK)
                .toList();
    }

    /**
     * Blend retrieval rank signal with pairwise relevance rather than replacing it.
     * A pure rerank score discards the retriever's evidence entirely, which loses
     * information when the two disagree for good reasons.
     */
    private double combined(double retrievalScore, double pairwise) {
        return 0.4 * retrievalScore + 0.6 * pairwise;
    }

    /** Jaccard-style coverage of query terms by the chunk. */
    private double overlap(Set<String> queryTerms, Set<String> chunkTerms) {
        if (queryTerms.isEmpty()) return 0;
        long matched = queryTerms.stream().filter(chunkTerms::contains).count();
        return (double) matched / queryTerms.size();
    }

    private Set<String> terms(String s) {
        return new HashSet<>(Arrays.asList(s.toLowerCase().split("\\W+")));
    }
}
