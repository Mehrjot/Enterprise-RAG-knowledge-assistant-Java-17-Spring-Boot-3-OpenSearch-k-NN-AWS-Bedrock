package com.enginedoc.guardrail;

import com.enginedoc.dto.Chunk;
import com.enginedoc.dto.RetrievalResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RelevanceGateTest {

    private final RelevanceGate gate = new RelevanceGate(0.5, 1);

    @Test
    @DisplayName("refuses when retrieval returns nothing")
    void refusesOnEmptyRetrieval() {
        var decision = gate.evaluate(List.of());
        assertFalse(decision.allowed());
        assertEquals("NO_RELEVANT_CONTEXT", decision.reasonCode());
    }

    @Test
    @DisplayName("refuses when the top score is below threshold")
    void refusesBelowThreshold() {
        var decision = gate.evaluate(List.of(result(0.2)));
        assertFalse(decision.allowed());
        assertEquals("BELOW_RELEVANCE_THRESHOLD", decision.reasonCode());
        assertTrue(decision.detail().contains("0.2"));
    }

    @Test
    @DisplayName("allows when the top score clears the threshold")
    void allowsAboveThreshold() {
        var decision = gate.evaluate(List.of(result(0.9), result(0.3)));
        assertTrue(decision.allowed());
        assertEquals(0.9, decision.topScore(), 0.0001);
    }

    @Test
    @DisplayName("decides on the top score only, not the tail")
    void judgesOnTopScoreOnly() {
        // A strong first hit followed by weak ones is a normal, answerable result.
        var decision = gate.evaluate(List.of(result(0.95), result(0.01), result(0.001)));
        assertTrue(decision.allowed());
    }

    @Test
    @DisplayName("threshold boundary is inclusive")
    void boundaryIsInclusive() {
        assertTrue(gate.evaluate(List.of(result(0.5))).allowed());
    }

    private RetrievalResult result(double score) {
        Chunk c = new Chunk("id", "doc", "file://d", "s", 1, 0, "text", "h", null, Map.of());
        return RetrievalResult.of(c, score, "test");
    }
}
