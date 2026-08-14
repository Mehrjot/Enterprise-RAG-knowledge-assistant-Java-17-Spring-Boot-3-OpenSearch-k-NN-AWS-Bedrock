package com.enginedoc.controller;

import com.enginedoc.eval.EvaluationHarness;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/eval")
public class EvaluationController {

    private final EvaluationHarness harness;

    public EvaluationController(EvaluationHarness harness) {
        this.harness = harness;
    }

    /** Runs the golden set and returns the metrics you can actually put on a resume. */
    @PostMapping("/run")
    public ResponseEntity<EvaluationHarness.EvaluationReport> run(
            @RequestParam(defaultValue = "8") int topK) {
        return ResponseEntity.ok(harness.run(topK));
    }
}
