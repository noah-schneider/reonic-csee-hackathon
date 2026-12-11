package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.pipeline.PipelineModels.VerificationReport;
import de.pitpath.sitevisit.pipeline.PipelineOrchestrator;
import de.pitpath.sitevisit.requests.PipelineRunRequest;
import de.pitpath.sitevisit.responses.PipelineRunResponse;
import de.pitpath.sitevisit.services.VisitJson;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}/runs")
@RequiredArgsConstructor
@Tag(name = "Pipeline runs")
public class PipelineRunController {

    private final PipelineOrchestrator pipeline;
    private final VisitJson json;

    @GetMapping
    @Operation(summary = "List pipeline runs for a visit")
    public List<PipelineRunResponse> list(@PathVariable UUID visitId) {
        return pipeline.list(visitId).stream().map(this::response).toList();
    }

    @PostMapping
    @Operation(summary = "Queue a pipeline run")
    public ResponseEntity<PipelineRunResponse> start(@PathVariable UUID visitId,
                                                    @RequestBody(required = false) PipelineRunRequest request) {
        PipelineRunEntity run = pipeline.startAsyncRun(visitId, request != null && request.incremental());
        return ResponseEntity.accepted().location(AppUrls.location("runs", run.getId())).body(response(run));
    }

    @GetMapping("/{runId}")
    @Operation(summary = "Get pipeline run status and verification")
    public PipelineRunResponse get(@PathVariable UUID visitId, @PathVariable UUID runId) {
        return response(pipeline.get(visitId, runId));
    }

    @GetMapping(value = "/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Stream pipeline stage events")
    public SseEmitter events(@PathVariable UUID visitId, @PathVariable UUID runId) {
        pipeline.get(visitId, runId);
        return pipeline.subscribe(runId);
    }

    private PipelineRunResponse response(PipelineRunEntity run) {
        return PipelineRunResponse.from(run, json.read(run.getVerificationJson(), VerificationReport.class));
    }
}
