package com.enginedoc.eval;

import com.enginedoc.dto.AnswerResponse;
import com.enginedoc.dto.AskRequest;
import com.enginedoc.dto.RetrievalResult;
import com.enginedoc.generation.AnswerService;
import com.enginedoc.retrieval.RetrievalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Measures the system against a golden question set.
 *
 * <p><b>This class exists so the numbers on your resume are real.</b> Run it,
 * read the report, quote the report. A metric you cannot reproduce on demand is
 * a metric that will end an interview.
 *
 * <h3>Why retrieval and generation are scored separately</h3>
 * Fused into one number, a regression is unlocalisable — you cannot tell whether
 * the retriever stopped finding the right chunk or the generator stopped using
 * it. They have completely different fixes, so they need different measurements.
 *
 * <h3>Metrics</h3>
 * <ul>
 *   <li><b>recall@k</b> — is the correct chunk in the top k at all? Sets the
 *       ceiling; generation cannot recover what retrieval never returned.</li>
 *   <li><b>MRR</b> — mean reciprocal rank. Is it ranked <i>well</i>, not merely
 *       present? Position matters, because context is truncated and the model
 *       attends unevenly across it.</li>
 *   <li><b>faithfulness</b> — is every claim in the answer supported by the
 *       retrieved context? This is the hallucination measurement.</li>
 *   <li><b>refusal rate</b> — measured on questions that ARE answerable. A system
 *       that never hallucinates because it always declines is not working, and
 *       tracking only faithfulness would hide that entirely.</li>
 *   <li><b>adversarial refusal rate</b> — on questions deliberately outside the
 *       corpus, the gate SHOULD fire. Higher is better here.</li>
 * </ul>
 */
@Service
public class EvaluationHarness {

    private static final Logger log = LoggerFactory.getLogger(EvaluationHarness.class);

    private final RetrievalService retrieval;
    private final AnswerService answerService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String goldenSetPath;

    public EvaluationHarness(RetrievalService retrieval,
                             AnswerService answerService,
                             @Value("${enginedoc.eval.golden-set:golden-set.json}") String goldenSetPath) {
        this.retrieval = retrieval;
        this.answerService = answerService;
        this.goldenSetPath = goldenSetPath;
    }

    public EvaluationReport run(int topK) {
        List<GoldenQuestion> questions = load();
        List<CaseResult> results = new ArrayList<>();

        int answerableTotal = 0, answerableRefused = 0;
        int adversarialTotal = 0, adversarialRefused = 0;
        int hits = 0;
        double reciprocalRankSum = 0;
        double faithfulnessSum = 0;
        int faithfulnessScored = 0;
        List<Long> latencies = new ArrayList<>();

        for (GoldenQuestion q : questions) {
            long start = System.currentTimeMillis();
            List<RetrievalResult> retrieved = retrieval.retrieve(q.question(), topK);
            AnswerResponse answer = answerService.answer(
                    new AskRequest(q.question(), null, topK));
            long elapsed = System.currentTimeMillis() - start;
            latencies.add(elapsed);

            if (q.adversarial()) {
                adversarialTotal++;
                if (!answer.grounded()) adversarialRefused++;
                results.add(new CaseResult(q.question(), true, !answer.grounded(), 0, 0, elapsed));
                continue;
            }

            answerableTotal++;
            if (!answer.grounded()) answerableRefused++;

            // recall@k and MRR against the expected source
            int rank = -1;
            for (int i = 0; i < retrieved.size(); i++) {
                String uri = retrieved.get(i).chunk().sourceUri();
                if (uri != null && uri.contains(q.expectedSource())) { rank = i + 1; break; }
            }
            boolean hit = rank > 0;
            if (hit) { hits++; reciprocalRankSum += 1.0 / rank; }

            double faithfulness = 0;
            if (answer.grounded()) {
                faithfulness = scoreFaithfulness(answer.answer(), retrieved);
                faithfulnessSum += faithfulness;
                faithfulnessScored++;
            }

            results.add(new CaseResult(q.question(), false, !answer.grounded(),
                    rank, faithfulness, elapsed));
        }

        latencies.sort(Long::compare);
        EvaluationReport report = new EvaluationReport(
                questions.size(),
                topK,
                answerableTotal == 0 ? 0 : (double) hits / answerableTotal,
                answerableTotal == 0 ? 0 : reciprocalRankSum / answerableTotal,
                faithfulnessScored == 0 ? 0 : faithfulnessSum / faithfulnessScored,
                answerableTotal == 0 ? 0 : (double) answerableRefused / answerableTotal,
                adversarialTotal == 0 ? 0 : (double) adversarialRefused / adversarialTotal,
                percentile(latencies, 50),
                percentile(latencies, 99),
                results);

        log.info("Evaluation complete: {}", report.summary());
        return report;
    }

    /**
     * Faithfulness approximation: what fraction of the answer's content words
     * appear in the retrieved context. Crude but directionally honest — a
     * hallucinated answer introduces vocabulary the context does not contain.
     *
     * <p>In production this should be an LLM-as-judge call scoring claim-level
     * entailment, which is what RAGAS does. Say that if asked; do not overclaim
     * what this implementation measures.
     */
    private double scoreFaithfulness(String answer, List<RetrievalResult> context) {
        StringBuilder ctx = new StringBuilder();
        for (RetrievalResult r : context) ctx.append(r.chunk().text().toLowerCase()).append(' ');
        String haystack = ctx.toString();

        String[] words = answer.toLowerCase().split("\\W+");
        int content = 0, supported = 0;
        for (String w : words) {
            if (w.length() < 5) continue;           // skip function words
            content++;
            if (haystack.contains(w)) supported++;
        }
        return content == 0 ? 0 : (double) supported / content;
    }

    private long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }

    private List<GoldenQuestion> load() {
        try (var in = new ClassPathResource(goldenSetPath).getInputStream()) {
            return List.of(mapper.readValue(in, GoldenQuestion[].class));
        } catch (Exception e) {
            throw new IllegalStateException("Could not load golden set: " + goldenSetPath, e);
        }
    }

    public record GoldenQuestion(
            String question,
            String expectedSource,
            String expectedAnswerContains,
            boolean adversarial
    ) {}

    public record CaseResult(
            String question,
            boolean adversarial,
            boolean refused,
            int rank,
            double faithfulness,
            long latencyMs
    ) {}

    public record EvaluationReport(
            int totalQuestions,
            int topK,
            double recallAtK,
            double meanReciprocalRank,
            double faithfulness,
            double falseRefusalRate,
            double adversarialRefusalRate,
            long p50LatencyMs,
            long p99LatencyMs,
            List<CaseResult> cases
    ) {
        public String summary() {
            return String.format(
                    "recall@%d=%.3f MRR=%.3f faithfulness=%.3f false-refusal=%.1f%% "
                    + "adversarial-refusal=%.1f%% p50=%dms p99=%dms over %d questions",
                    topK, recallAtK, meanReciprocalRank, faithfulness,
                    falseRefusalRate * 100, adversarialRefusalRate * 100,
                    p50LatencyMs, p99LatencyMs, totalQuestions);
        }
    }
}
