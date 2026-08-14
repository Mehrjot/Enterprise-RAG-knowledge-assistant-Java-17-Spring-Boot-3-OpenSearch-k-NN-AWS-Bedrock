package com.enginedoc.controller;

import com.enginedoc.dto.AnswerResponse;
import com.enginedoc.dto.AskRequest;
import com.enginedoc.generation.AnswerService;
import com.enginedoc.memory.ConversationMemory;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class AskController {

    private final AnswerService answerService;
    private final ConversationMemory memory;

    public AskController(AnswerService answerService, ConversationMemory memory) {
        this.answerService = answerService;
        this.memory = memory;
    }

    @PostMapping("/ask")
    public ResponseEntity<AnswerResponse> ask(@Valid @RequestBody AskRequest request) {
        return ResponseEntity.ok(answerService.answer(request));
    }

    @GetMapping("/sessions/{sessionId}/history")
    public ResponseEntity<List<ConversationMemory.Turn>> history(@PathVariable String sessionId) {
        return ResponseEntity.ok(memory.history(sessionId));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ResponseEntity<Void> clear(@PathVariable String sessionId) {
        memory.clear(sessionId);
        return ResponseEntity.noContent().build();
    }
}
