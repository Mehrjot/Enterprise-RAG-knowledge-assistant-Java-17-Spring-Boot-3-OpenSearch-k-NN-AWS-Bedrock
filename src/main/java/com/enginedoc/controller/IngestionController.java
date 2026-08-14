package com.enginedoc.controller;

import com.enginedoc.ingestion.IngestionService;
import com.enginedoc.retrieval.OpenSearchVectorStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ingest")
public class IngestionController {

    private final IngestionService ingestion;
    private final OpenSearchVectorStore store;

    public IngestionController(IngestionService ingestion, OpenSearchVectorStore store) {
        this.ingestion = ingestion;
        this.store = store;
    }

    @PostMapping
    public ResponseEntity<IngestionService.IngestionReport> ingestAll() {
        return ResponseEntity.ok(ingestion.ingestAll());
    }

    @PostMapping("/{key}")
    public ResponseEntity<IngestionService.IngestionReport> ingestOne(@PathVariable String key) {
        return ResponseEntity.ok(ingestion.ingestOne(key));
    }

    @DeleteMapping("/index")
    public ResponseEntity<Void> reset() {
        store.deleteIndex();
        store.ensureIndex();
        return ResponseEntity.noContent().build();
    }
}
