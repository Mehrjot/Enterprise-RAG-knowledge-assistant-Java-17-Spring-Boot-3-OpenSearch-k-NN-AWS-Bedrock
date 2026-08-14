package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Decorator adding a content-hash cache in front of the real embedding provider.
 *
 * <p>This is the single largest cost saving in the ingestion pipeline. Enterprise
 * document sets are re-ingested frequently — a nightly sync, a re-index after a
 * mapping change — but the overwhelming majority of chunks are byte-identical
 * between runs. Keying on SHA-256 of the chunk text means an unchanged chunk is
 * never re-embedded, so re-ingestion cost is proportional to what actually
 * changed rather than to corpus size.
 *
 * <p>The cache is keyed on {@code modelId + ":" + sha256(text)}. Including the
 * model id matters: embeddings from two different models are not comparable, so
 * a model upgrade must produce a cache miss rather than silently returning
 * vectors from the old space.
 *
 * <p>Uses {@link ConcurrentHashMap}, which locks per-bin via CAS rather than
 * locking the whole table, so concurrent ingestion workers do not serialise here.
 */
@Service
public class CachingEmbeddingService implements EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(CachingEmbeddingService.class);

    private final EmbeddingService delegate;
    private final Map<String, float[]> cache = new ConcurrentHashMap<>();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();

    public CachingEmbeddingService(EmbeddingProvider delegate) {
        this.delegate = delegate;
    }

    @Override
    public float[] embed(String text) {
        String key = cacheKey(text);
        float[] cached = cache.get(key);
        if (cached != null) {
            hits.incrementAndGet();
            return cached;
        }
        misses.incrementAndGet();
        float[] vector = delegate.embed(text);
        cache.put(key, vector);
        return vector;
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        List<float[]> results = new ArrayList<>(texts.size());
        List<String> toFetch = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();

        for (int i = 0; i < texts.size(); i++) {
            float[] cached = cache.get(cacheKey(texts.get(i)));
            results.add(cached);
            if (cached == null) {
                toFetch.add(texts.get(i));
                positions.add(i);
                misses.incrementAndGet();
            } else {
                hits.incrementAndGet();
            }
        }

        if (!toFetch.isEmpty()) {
            List<float[]> fetched = delegate.embedBatch(toFetch);
            for (int i = 0; i < fetched.size(); i++) {
                results.set(positions.get(i), fetched.get(i));
                cache.put(cacheKey(toFetch.get(i)), fetched.get(i));
            }
        }
        return results;
    }

    @Override
    public List<Chunk> embedChunks(List<Chunk> chunks) {
        List<String> texts = chunks.stream().map(Chunk::text).toList();
        List<float[]> vectors = embedBatch(texts);
        List<Chunk> out = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            out.add(chunks.get(i).withEmbedding(vectors.get(i)));
        }
        log.info("Embedded {} chunks — cache hit rate {}%", chunks.size(),
                String.format("%.1f", hitRate() * 100));
        return out;
    }

    @Override public int dimensions() { return delegate.dimensions(); }
    @Override public String modelId() { return delegate.modelId(); }

    public double hitRate() {
        long h = hits.get(), m = misses.get();
        return (h + m) == 0 ? 0 : (double) h / (h + m);
    }

    public long cacheSize() { return cache.size(); }
    public long hitCount() { return hits.get(); }
    public long missCount() { return misses.get(); }

    private String cacheKey(String text) {
        return modelId() + ":" + sha256(text);
    }

    static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
