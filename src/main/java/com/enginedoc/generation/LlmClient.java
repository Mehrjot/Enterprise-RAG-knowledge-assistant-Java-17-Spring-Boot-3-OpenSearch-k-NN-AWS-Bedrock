package com.enginedoc.generation;

public interface LlmClient {
    String complete(String systemPrompt, String userPrompt);
    String modelId();
}
