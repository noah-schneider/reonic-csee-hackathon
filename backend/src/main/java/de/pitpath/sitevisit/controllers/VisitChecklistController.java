package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.pipeline.PipelineModels.FollowUpDraft;
import de.pitpath.sitevisit.requests.FollowUpRequest;
import de.pitpath.sitevisit.requests.ItemOverrideRequest;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import de.pitpath.sitevisit.services.VisitService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}")
@RequiredArgsConstructor
@Tag(name = "Visit checklists")
public class VisitChecklistController {

    private final VisitService visits;

    @GetMapping("/checklist")
    @Operation(summary = "Get the visit checklist with evidence and completion")
    public VisitChecklistResponse checklist(@PathVariable UUID visitId) {
        return visits.checklist(visitId);
    }

    @GetMapping("/checklist/export")
    @Operation(summary = "Export the filled checklist in visualizer format")
    public FilledChecklist export(@PathVariable UUID visitId) {
        return visits.exportChecklist(visitId);
    }

    @PatchMapping("/items/{itemId}")
    @Operation(summary = "Save and lock an operator answer")
    public VisitChecklistResponse override(@PathVariable UUID visitId, @PathVariable String itemId,
                                           @Valid @RequestBody ItemOverrideRequest request) {
        return visits.override(visitId, itemId, request);
    }

    @DeleteMapping("/items/{itemId}")
    @Operation(summary = "Unlock an answer and restore its value before operator edits")
    public VisitChecklistResponse restore(@PathVariable UUID visitId, @PathVariable String itemId) {
        return visits.restore(visitId, itemId);
    }

    @PostMapping("/follow-up")
    @Operation(summary = "Draft a follow-up about missing visit evidence")
    public FollowUpDraft followUp(@PathVariable UUID visitId, @Valid @RequestBody(required = false) FollowUpRequest request) {
        return visits.followUp(visitId, request == null ? new FollowUpRequest(null, null, null, null, false) : request);
    }
}
