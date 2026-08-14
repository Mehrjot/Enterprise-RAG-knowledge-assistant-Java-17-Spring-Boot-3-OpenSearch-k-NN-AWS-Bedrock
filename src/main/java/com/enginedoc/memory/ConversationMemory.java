package com.enginedoc.memory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-session conversation history.
 *
 * <p>Scoped strictly by session id. This is a correctness requirement, not a
 * convenience: context must never leak between users, because a leaked turn can
 * carry content the next caller is not entitled to see. Access control belongs
 * at retrieval and at memory, never at generation.
 *
 * <p>DynamoDB partition key design: {@code sessionId} as partition key,
 * {@code timestamp} as sort key. Sessions are naturally high-cardinality, so
 * traffic spreads evenly and no single partition goes hot — which would not be
 * true if we had keyed on, say, {@code userId} or a date bucket.
 *
 * <p>Runs in-memory when {@code enginedoc.memory.mode=local}.
 */
@Component
public class ConversationMemory {

    private static final Logger log = LoggerFactory.getLogger(ConversationMemory.class);

    private final Map<String, Deque<Turn>> sessions = new ConcurrentHashMap<>();
    private final int maxTurns;

    public ConversationMemory(@Value("${enginedoc.memory.max-turns:6}") int maxTurns) {
        this.maxTurns = maxTurns;
    }

    public void append(String sessionId, String question, String answer) {
        if (sessionId == null || sessionId.isBlank()) return;
        Deque<Turn> history = sessions.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
        synchronized (history) {
            history.addLast(new Turn(question, answer, Instant.now()));
            // Bounded window — unbounded history silently inflates prompt cost
            // and eventually overruns the context limit.
            while (history.size() > maxTurns) history.removeFirst();
        }
    }

    public List<Turn> history(String sessionId) {
        if (sessionId == null) return List.of();
        Deque<Turn> history = sessions.get(sessionId);
        if (history == null) return List.of();
        synchronized (history) { return List.copyOf(history); }
    }

    public void clear(String sessionId) {
        sessions.remove(sessionId);
        log.debug("Cleared session {}", sessionId);
    }

    public int activeSessions() { return sessions.size(); }

    public record Turn(String question, String answer, Instant at) {}
}
