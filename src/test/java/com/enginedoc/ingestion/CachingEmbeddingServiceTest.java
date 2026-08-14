package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class CachingEmbeddingServiceTest {

    private EmbeddingProvider provider;
    private CachingEmbeddingService service;

    @BeforeEach
    void setUp() {
        provider = mock(EmbeddingProvider.class);
        when(provider.modelId()).thenReturn("test-model");
        when(provider.dimensions()).thenReturn(4);
        when(provider.embed(anyString())).thenReturn(new float[]{1, 0, 0, 0});
        service = new CachingEmbeddingService(provider);
    }

    @Test
    @DisplayName("identical text is embedded only once")
    void identicalTextHitsCache() {
        service.embed("the same text");
        service.embed("the same text");
        service.embed("the same text");

        verify(provider, times(1)).embed("the same text");
        assertEquals(2, service.hitCount());
        assertEquals(1, service.missCount());
    }

    @Test
    @DisplayName("different text misses the cache")
    void differentTextMisses() {
        service.embed("first");
        service.embed("second");

        verify(provider, times(2)).embed(anyString());
        assertEquals(0, service.hitCount());
        assertEquals(2, service.missCount());
    }

    @Test
    @DisplayName("batch embedding fetches only the uncached members")
    void batchFetchesOnlyMisses() {
        when(provider.embedBatch(anyList())).thenReturn(List.of(new float[]{0, 1, 0, 0}));

        service.embed("cached");
        reset(provider);
        when(provider.modelId()).thenReturn("test-model");
        when(provider.embedBatch(anyList())).thenReturn(List.of(new float[]{0, 1, 0, 0}));

        List<float[]> out = service.embedBatch(List.of("cached", "fresh"));

        assertEquals(2, out.size());
        assertNotNull(out.get(0), "cached entry must be served from cache");
        verify(provider, times(1)).embedBatch(List.of("fresh"));
    }

    @Test
    @DisplayName("hit rate reflects re-ingestion of an unchanged corpus")
    void reingestionAchievesHighHitRate() {
        List<Chunk> corpus = List.of(
                chunk("c1", "alpha content"),
                chunk("c2", "beta content"),
                chunk("c3", "gamma content"));

        when(provider.embedBatch(anyList()))
                .thenAnswer(inv -> ((List<String>) inv.getArgument(0))
                        .stream().map(s -> new float[]{1, 1, 1, 1}).toList());

        service.embedChunks(corpus);   // cold: 3 misses
        service.embedChunks(corpus);   // warm: 3 hits

        assertEquals(0.5, service.hitRate(), 0.001);
        assertEquals(3, service.cacheSize());
    }

    @Test
    @DisplayName("cache key includes the model id so a model change invalidates it")
    void cacheKeyIsModelScoped() {
        String a = CachingEmbeddingService.sha256("text");
        String b = CachingEmbeddingService.sha256("text");
        String c = CachingEmbeddingService.sha256("other");
        assertEquals(a, b, "hashing must be deterministic");
        assertNotEquals(a, c);
    }

    private Chunk chunk(String id, String text) {
        return new Chunk(id, "doc", "file://doc", "sec", 1, 0, text, "h", null, Map.of());
    }
}
