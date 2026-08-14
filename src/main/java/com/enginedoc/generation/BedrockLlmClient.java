package com.enginedoc.generation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * LLM completion with retry discipline.
 *
 * <h3>Exponential backoff WITH jitter</h3>
 * A fixed-interval retry is an amplifier, not a recovery mechanism. Under a
 * provider rate-limit event every failing caller retries on the same schedule,
 * so you generate maximum load against a dependency that is already struggling —
 * a retry storm. Exponential backoff spreads attempts over time; jitter
 * de-synchronises callers that failed simultaneously. Without jitter, backoff
 * still leaves every client retrying in lockstep, just at widening intervals.
 *
 * <h3>Retryable vs terminal</h3>
 * A 400 from a malformed payload will fail identically on every attempt. Retrying
 * it six times burns latency budget and adds load to fix nothing. Only transient
 * classes — 429, 5xx, timeouts — are retried; everything else fails fast.
 *
 * <p>Temperature is near zero by default: the task is faithful extraction from
 * supplied context, and sampling variety is purely a source of error here.
 */
@Component
public class BedrockLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(BedrockLlmClient.class);

    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();

    private final String mode;
    private final String modelId;
    private final String endpoint;
    private final double temperature;
    private final int maxTokens;
    private final int maxRetries;
    private final long baseBackoffMs;

    public BedrockLlmClient(
            @Value("${enginedoc.llm.mode:local}") String mode,
            @Value("${enginedoc.llm.model-id:anthropic.claude-3-5-sonnet-20240620-v1:0}") String modelId,
            @Value("${enginedoc.llm.endpoint:}") String endpoint,
            @Value("${enginedoc.llm.temperature:0.0}") double temperature,
            @Value("${enginedoc.llm.max-tokens:1024}") int maxTokens,
            @Value("${enginedoc.llm.max-retries:4}") int maxRetries,
            @Value("${enginedoc.llm.base-backoff-ms:200}") long baseBackoffMs) {
        this.mode = mode;
        this.modelId = modelId;
        this.endpoint = endpoint;
        this.temperature = temperature;
        this.maxTokens = maxTokens;
        this.maxRetries = maxRetries;
        this.baseBackoffMs = baseBackoffMs;
    }

    @Override
    public String complete(String systemPrompt, String userPrompt) {
        if (!"bedrock".equals(mode)) {
            return localComplete(userPrompt);
        }
        RuntimeException last = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                return invoke(systemPrompt, userPrompt);
            } catch (TerminalLlmException e) {
                throw e;                       // never retried
            } catch (RuntimeException e) {
                last = e;
                if (attempt == maxRetries) break;
                long delay = backoffWithJitter(attempt);
                log.warn("LLM attempt {}/{} failed ({}), retrying in {}ms",
                        attempt + 1, maxRetries + 1, e.getMessage(), delay);
                sleep(delay);
            }
        }
        throw new LlmException("LLM failed after " + (maxRetries + 1) + " attempts", last);
    }

    /**
     * Full jitter: a uniform random draw from [0, exponential ceiling]. Bounded to
     * keep the worst case inside the request's latency budget.
     */
    long backoffWithJitter(int attempt) {
        long ceiling = Math.min(baseBackoffMs * (1L << attempt), 8_000L);
        return ThreadLocalRandom.current().nextLong(0, ceiling + 1);
    }

    private String invoke(String systemPrompt, String userPrompt) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            String body = mapper.writeValueAsString(Map.of(
                    "anthropic_version", "bedrock-2023-05-31",
                    "max_tokens", maxTokens,
                    "temperature", temperature,
                    "system", systemPrompt,
                    "messages", List.of(Map.of("role", "user", "content", userPrompt))));

            String url = endpoint + "/model/" + modelId + "/invoke";
            String response = rest.postForObject(url, new HttpEntity<>(body, headers), String.class);
            JsonNode content = mapper.readTree(response).path("content");
            return content.isArray() && content.size() > 0
                    ? content.get(0).path("text").asText()
                    : "";
        } catch (org.springframework.web.client.HttpClientErrorException e) {
            if (e.getStatusCode().value() == 429) {
                throw new LlmException("Rate limited", e);          // retryable
            }
            throw new TerminalLlmException("Client error " + e.getStatusCode(), e);
        } catch (org.springframework.web.client.HttpServerErrorException e) {
            throw new LlmException("Server error " + e.getStatusCode(), e);  // retryable
        } catch (Exception e) {
            throw new LlmException("LLM invocation failed", e);
        }
    }

    /** Offline stub so the pipeline runs with no credentials. Extracts, never invents. */
    private String localComplete(String userPrompt) {
        int idx = userPrompt.indexOf("[S1]");
        if (idx < 0) return "INSUFFICIENT_CONTEXT";
        int end = userPrompt.indexOf("\n---\n", idx);
        String snippet = userPrompt.substring(idx, end < 0 ? Math.min(userPrompt.length(), idx + 600) : end);
        return snippet.replaceFirst("\\[S1\\][^\\n]*\\n", "").trim() + " [S1]";
    }

    @Override public String modelId() { return modelId; }

    private void sleep(long ms) {
        try { Thread.sleep(ms); }
        catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    public static class LlmException extends RuntimeException {
        public LlmException(String m, Throwable c) { super(m, c); }
    }

    /** Non-retryable: the same request will fail the same way every time. */
    public static class TerminalLlmException extends LlmException {
        public TerminalLlmException(String m, Throwable c) { super(m, c); }
    }
}
