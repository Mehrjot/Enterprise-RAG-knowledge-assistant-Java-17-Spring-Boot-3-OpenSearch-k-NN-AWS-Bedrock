package com.enginedoc.generation;

import com.enginedoc.dto.AnswerResponse;
import com.enginedoc.dto.AskRequest;
import com.enginedoc.dto.RetrievalResult;
import com.enginedoc.guardrail.RelevanceGate;
import com.enginedoc.memory.ConversationMemory;
import com.enginedoc.retrieval.RetrievalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * The synchronous query path: retrieve -> gate -> generate -> verify -> cite.
 *
 * <p>The gate runs BEFORE generation, not after. Filtering a bad answer after the
 * fact still costs a full LLM call in latency and money, and still risks the
 * answer escaping if the filter is imperfect. Refusing on retrieval evidence is
 * cheaper and more reliable.
 */
@Service
public class AnswerService {

    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);
    private static final String INSUFFICIENT = "INSUFFICIENT_CONTEXT";

    private final RetrievalService retrieval;
    private final RelevanceGate gate;
    private final PromptBuilder promptBuilder;
    private final LlmClient llm;
    private final ConversationMemory memory;

    public AnswerService(RetrievalService retrieval,
                         RelevanceGate gate,
                         PromptBuilder promptBuilder,
                         LlmClient llm,
                         ConversationMemory memory) {
        this.retrieval = retrieval;
        this.gate = gate;
        this.promptBuilder = promptBuilder;
        this.llm = llm;
        this.memory = memory;
    }

    public AnswerResponse answer(AskRequest request) {
        long retrievalStart = System.currentTimeMillis();
        List<RetrievalResult> context = retrieval.retrieve(request.question(), request.effectiveTopK());
        long retrievalMs = System.currentTimeMillis() - retrievalStart;

        RelevanceGate.Decision decision = gate.evaluate(context);
        if (!decision.allowed()) {
            log.info("Refused: {} — {}", decision.reasonCode(), decision.detail());
            return AnswerResponse.refused(decision.reasonCode(),
                    new AnswerResponse.Diagnostics(context.size(), 0, retrievalMs, 0, llm.modelId()));
        }

        long genStart = System.currentTimeMillis();
        String raw = llm.complete(
                promptBuilder.systemPrompt(),
                promptBuilder.userPrompt(request.question(), context));
        long genMs = System.currentTimeMillis() - genStart;

        var diagnostics = new AnswerResponse.Diagnostics(
                context.size(), decision.topScore(), retrievalMs, genMs, llm.modelId());

        // The model was instructed to emit this token when context is inadequate.
        // Honour it rather than passing through a hedged non-answer.
        if (raw == null || raw.isBlank() || raw.contains(INSUFFICIENT)) {
            return AnswerResponse.refused("MODEL_DECLINED", diagnostics);
        }

        memory.append(request.sessionId(), request.question(), raw);

        return new AnswerResponse(raw.strip(), true, null, citations(context), diagnostics);
    }

    private List<AnswerResponse.Citation> citations(List<RetrievalResult> context) {
        return context.stream()
                .map(r -> new AnswerResponse.Citation(
                        r.chunk().sourceUri(), r.chunk().section(),
                        r.chunk().pageNumber(), r.score()))
                .toList();
    }
}
