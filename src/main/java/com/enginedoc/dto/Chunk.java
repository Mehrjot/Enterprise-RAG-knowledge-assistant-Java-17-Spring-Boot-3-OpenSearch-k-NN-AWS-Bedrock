package com.enginedoc.dto;

import java.util.Map;
import java.util.Objects;

/**
 * A retrievable unit of a document.
 *
 * Design note: a chunk must be semantically self-contained, because it will be
 * retrieved and shown to the model alone, without its neighbours. Metadata is
 * carried on every chunk so answers can be cited back to a source and section —
 * citation is what makes the system auditable, and auditability is what makes
 * it trustworthy.
 */
public record Chunk(
        String id,
        String documentId,
        String sourceUri,
        String section,
        int pageNumber,
        int ordinal,
        String text,
        String contentHash,
        float[] embedding,
        Map<String, String> metadata
) {
    public Chunk {
        Objects.requireNonNull(id, "chunk id required");
        Objects.requireNonNull(text, "chunk text required");
    }

    public Chunk withEmbedding(float[] vector) {
        return new Chunk(id, documentId, sourceUri, section, pageNumber,
                ordinal, text, contentHash, vector, metadata);
    }

    /** ~4 chars per token is the standard rough heuristic for English text. */
    public int tokenEstimate() {
        return Math.max(1, text.length() / 4);
    }
}
