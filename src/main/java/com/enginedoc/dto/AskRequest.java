package com.enginedoc.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AskRequest(
        @NotBlank @Size(max = 2000) String question,
        String sessionId,
        Integer topK
) {
    public int effectiveTopK() {
        return topK == null ? 8 : Math.min(Math.max(topK, 1), 50);
    }
}
