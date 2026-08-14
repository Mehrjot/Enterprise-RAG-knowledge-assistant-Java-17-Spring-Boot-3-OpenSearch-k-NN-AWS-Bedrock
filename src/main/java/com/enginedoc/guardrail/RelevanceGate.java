package com.enginedoc.guardrail;

import com.enginedoc.dto.RetrievalResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Refuses generation when retrieval did not return anything relevant enough.
 *
 * <p>This is the fix for the most damaging RAG failure mode: retrieval returns
 * nothing useful, and the model answers anyway from parametric knowledge, in the
 * same confident register it uses when it is right. A wrong answer that looks
 * authoritative is worse than no answer, because it costs you trust in every
 * correct answer alongside it.
 *
 * <p>Deliberately deterministic. The model cannot be relied on to constrain the
 * model — the check has to sit outside it.
 *
 * <p>The threshold is a real trade-off and must be tuned against an evaluation
 * set, not guessed. Too high and you get false refusals on answerable questions;
 * too low and hallucinations pass. Track both rates — a system that never
 * hallucinates because it always refuses is not a working system.
 */
@Component
public class RelevanceGate {

    private static final Logger log = LoggerFactory.getLogger(RelevanceGate.class);

    private final double minTopScore;
    private final int minChunks;

    public RelevanceGate(
            @Value("${enginedoc.guardrail.min-top-score:0.015}") double minTopScore,
            @Value("${enginedoc.guardrail.min-chunks:1}") int minChunks) {
        this.minTopScore = minTopScore;
        this.minChunks = minChunks;
    }

    public Decision evaluate(List<RetrievalResult> results) {
        if (results.size() < minChunks) {
            log.debug("Refusing: {} chunks retrieved, minimum {}", results.size(), minChunks);
            return Decision.refuse("NO_RELEVANT_CONTEXT",
                    "Retrieval returned " + results.size() + " chunks, below minimum " + minChunks);
        }
        double top = results.get(0).score();
        if (top < minTopScore) {
            log.debug("Refusing: top score {} below threshold {}", top, minTopScore);
            return Decision.refuse("BELOW_RELEVANCE_THRESHOLD",
                    String.format("Top score %.4f below threshold %.4f", top, minTopScore));
        }
        return Decision.allow(top);
    }

    public record Decision(boolean allowed, String reasonCode, String detail, double topScore) {
        static Decision allow(double topScore) { return new Decision(true, null, null, topScore); }
        static Decision refuse(String code, String detail) { return new Decision(false, code, detail, 0); }
    }
}
