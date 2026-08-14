package com.enginedoc.dto;

public record RetrievalResult(Chunk chunk, double score, String matchType) {
    public static RetrievalResult of(Chunk c, double score, String matchType) {
        return new RetrievalResult(c, score, matchType);
    }
}
