package com.enginedoc.retrieval;

import com.enginedoc.dto.Chunk;
import com.enginedoc.dto.RetrievalResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RerankerTest {

    private final Reranker reranker = new Reranker();

    @Test
    @DisplayName("promotes the chunk that actually answers the question")
    void promotesRelevantChunk() {
        var weakButHighlyRanked = result("c1", "General overview of unrelated topics.", 0.9);
        var strongButLowRanked = result("c2",
                "The maximum retry count is four attempts with exponential backoff.", 0.4);

        var out = reranker.rerank("what is the maximum retry count",
                List.of(weakButHighlyRanked, strongButLowRanked), 2);

        assertEquals("c2", out.get(0).chunk().id(),
                "the chunk containing the answer should be reranked to the top");
    }

    @Test
    @DisplayName("truncates to topK")
    void truncatesToTopK() {
        var out = reranker.rerank("retry",
                List.of(result("a", "retry policy", 0.5),
                        result("b", "retry count", 0.4),
                        result("c", "unrelated", 0.3)), 2);
        assertEquals(2, out.size());
    }

    @Test
    @DisplayName("blends retrieval score rather than discarding it")
    void blendsRetrievalSignal() {
        // Identical text, different retrieval scores: the retriever's evidence
        // must still break the tie.
        var out = reranker.rerank("retry count",
                List.of(result("low", "retry count is four", 0.1),
                        result("high", "retry count is four", 0.9)), 2);
        assertEquals("high", out.get(0).chunk().id());
    }

    @Test
    @DisplayName("marks results as reranked for diagnostics")
    void tagsMatchType() {
        var out = reranker.rerank("x", List.of(result("a", "x", 0.5)), 1);
        assertEquals("reranked", out.get(0).matchType());
    }

    private RetrievalResult result(String id, String text, double score) {
        Chunk c = new Chunk(id, "doc", "file://d", "sec", 1, 0, text, "h", null, Map.of());
        return RetrievalResult.of(c, score, "hybrid");
    }
}
