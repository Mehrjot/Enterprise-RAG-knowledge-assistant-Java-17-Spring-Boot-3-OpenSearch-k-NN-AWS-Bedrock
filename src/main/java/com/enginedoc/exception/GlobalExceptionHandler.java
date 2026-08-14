package com.enginedoc.exception;

import com.enginedoc.generation.BedrockLlmClient;
import com.enginedoc.retrieval.OpenSearchVectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> validation(MethodArgumentNotValidException e) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .orElse("Invalid request");
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }

    @ExceptionHandler(OpenSearchVectorStore.VectorStoreException.class)
    public ResponseEntity<Map<String, Object>> vectorStore(Exception e) {
        log.error("Vector store unavailable", e);
        return body(HttpStatus.SERVICE_UNAVAILABLE, "RETRIEVAL_UNAVAILABLE",
                "The search index is unreachable. Retry shortly.");
    }

    @ExceptionHandler(BedrockLlmClient.LlmException.class)
    public ResponseEntity<Map<String, Object>> llm(Exception e) {
        log.error("LLM call failed", e);
        return body(HttpStatus.BAD_GATEWAY, "GENERATION_FAILED",
                "The language model could not be reached. Retry shortly.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> generic(Exception e) {
        log.error("Unhandled exception", e);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "Something went wrong handling this request.");
    }

    private ResponseEntity<Map<String, Object>> body(HttpStatus status, String code, String detail) {
        return ResponseEntity.status(status).body(Map.of(
                "code", code,
                "detail", detail,
                "timestamp", Instant.now().toString()));
    }
}
