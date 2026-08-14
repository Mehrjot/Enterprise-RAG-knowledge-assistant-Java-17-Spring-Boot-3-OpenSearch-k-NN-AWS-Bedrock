package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The real embedding call, behind {@link CachingEmbeddingService}.
 *
 * <p>Two modes, selected by {@code enginedoc.embedding.mode}:
 * <ul>
 *   <li><b>bedrock</b> — Amazon Titan Embeddings via the Bedrock runtime.
 *       1536 dimensions. This is the production path.</li>
 *   <li><b>local</b> — a deterministic hash-based pseudo-embedding. This is NOT a
 *       semantic model and produces meaningless similarity. It exists so the full
 *       pipeline, index mapping, k-NN query path and test suite can run offline
 *       with no credentials and no cost. Never benchmark retrieval quality in
 *       this mode; the numbers are noise.</li>
 * </ul>
 */
@Component
public class EmbeddingProvider implements EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingProvider.class);

    private final String mode;
    private final String modelId;
    private final int dimensions;
    private final String bedrockEndpoint;
    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();

    public EmbeddingProvider(
            @Value("${enginedoc.embedding.mode:local}") String mode,
            @Value("${enginedoc.embedding.model-id:amazon.titan-embed-text-v2:0}") String modelId,
            @Value("${enginedoc.embedding.dimensions:1536}") int dimensions,
            @Value("${enginedoc.embedding.bedrock-endpoint:}") String bedrockEndpoint) {
        this.mode = mode;
        this.modelId = modelId;
        this.dimensions = dimensions;
        this.bedrockEndpoint = bedrockEndpoint;
        if ("local".equals(mode)) {
            log.warn("Embedding mode=local — deterministic pseudo-vectors. "
                    + "Pipeline is exercised end to end but similarity is meaningless. "
                    + "Set enginedoc.embedding.mode=bedrock for real retrieval quality.");
        } else {
            log.info("Embedding mode=bedrock model={} dims={}", modelId, dimensions);
        }
    }

    @Override
    public float[] embed(String text) {
        return "bedrock".equals(mode) ? bedrockEmbed(text) : localEmbed(text);
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (String t : texts) out.add(embed(t));
        return out;
    }

    @Override
    public List<Chunk> embedChunks(List<Chunk> chunks) {
        List<Chunk> out = new ArrayList<>(chunks.size());
        for (Chunk c : chunks) out.add(c.withEmbedding(embed(c.text())));
        return out;
    }

    @Override public int dimensions() { return dimensions; }
    @Override public String modelId() { return modelId; }

    private float[] bedrockEmbed(String text) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            String body = mapper.writeValueAsString(Map.of(
                    "inputText", text,
                    "dimensions", dimensions,
                    "normalize", true));
            String url = bedrockEndpoint + "/model/" + modelId + "/invoke";
            String response = rest.postForObject(url, new HttpEntity<>(body, headers), String.class);
            JsonNode node = mapper.readTree(response).get("embedding");
            float[] vector = new float[node.size()];
            for (int i = 0; i < node.size(); i++) vector[i] = (float) node.get(i).asDouble();
            return normalize(vector);
        } catch (Exception e) {
            throw new EmbeddingException("Bedrock embedding failed", e);
        }
    }

    /**
     * Deterministic offline vector. Seeds a simple LCG from SHA-256 of the input
     * so identical text always yields an identical vector — which is what makes
     * the cache, the index and the tests behave realistically without a provider.
     */
    private float[] localEmbed(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.toLowerCase().getBytes(StandardCharsets.UTF_8));
            long seed = 0;
            for (int i = 0; i < 8; i++) seed = (seed << 8) | (digest[i] & 0xFFL);

            float[] v = new float[dimensions];
            long state = seed == 0 ? 1 : seed;
            for (int i = 0; i < dimensions; i++) {
                state = state * 6364136223846793005L + 1442695040888963407L;
                v[i] = ((state >>> 33) / (float) (1L << 31)) - 1.0f;
            }

            // Mix in token presence so lexically similar texts land nearer each
            // other. Crude, but it makes local-mode smoke tests non-degenerate.
            for (String token : text.toLowerCase().split("\\W+")) {
                if (token.isEmpty()) continue;
                int idx = Math.abs(token.hashCode()) % dimensions;
                v[idx] += 0.5f;
            }
            return normalize(v);
        } catch (Exception e) {
            throw new EmbeddingException("Local embedding failed", e);
        }
    }

    /**
     * L2-normalise. With unit vectors, cosine similarity and dot product are
     * equivalent, which lets OpenSearch use the cheaper space type without
     * changing the ranking.
     */
    static float[] normalize(float[] v) {
        double sum = 0;
        for (float f : v) sum += f * f;
        double norm = Math.sqrt(sum);
        if (norm == 0) return v;
        for (int i = 0; i < v.length; i++) v[i] /= (float) norm;
        return v;
    }

    public static class EmbeddingException extends RuntimeException {
        public EmbeddingException(String m, Throwable c) { super(m, c); }
    }
}
