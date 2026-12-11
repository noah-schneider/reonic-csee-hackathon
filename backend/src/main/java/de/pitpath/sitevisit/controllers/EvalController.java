package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.eval.EvalScoringService;
import de.pitpath.sitevisit.requests.EvalRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AppUrls.EVAL)
@RequiredArgsConstructor
@Tag(name = "Evaluation")
public class EvalController {

    private final EvalScoringService scoring;

    @PostMapping("/run")
    @Operation(summary = "Evaluate the pipeline against selected visit cases")
    public EvalScoringService.Report run(@Valid @RequestBody(required = false) EvalRequest request) {
        return scoring.run(request == null ? null : request.cases(), request == null ? null : request.label());
    }
}
