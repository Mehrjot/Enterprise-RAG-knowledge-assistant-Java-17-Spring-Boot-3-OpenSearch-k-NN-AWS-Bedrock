package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;

import java.util.List;

public interface EmbeddingService {
    float[] embed(String text);
    List<float[]> embedBatch(List<String> texts);
    List<Chunk> embedChunks(List<Chunk> chunks);
    int dimensions();
    String modelId();
}
