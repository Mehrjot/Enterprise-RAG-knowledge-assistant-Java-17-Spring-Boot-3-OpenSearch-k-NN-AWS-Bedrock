package com.enginedoc.dto;

import java.util.List;

public record AnswerResponse(
        String answer,
        boolean grounded,
        String refusalReason,
        List<Citation> citations,
        Diagnostics diagnostics
) {
    public record Citation(String sourceUri, String section, int pageNumber, double score) {}

    public record Diagnostics(
            int chunksRetrieved,
            double topScore,
            long retrievalLatencyMs,
            long generationLatencyMs,
            String modelId
    ) {}

    public static AnswerResponse refused(String reason, Diagnostics d) {
        return new AnswerResponse(
                "I don't have enough information in the indexed documents to answer that.",
                false, reason, List.of(), d);
    }
}
