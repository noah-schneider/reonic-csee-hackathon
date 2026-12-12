package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.pipeline.PipelineModels.FollowUpDraft;
import de.pitpath.sitevisit.requests.FollowUpRequest;
import de.pitpath.sitevisit.requests.ItemOverrideRequest;
import de.pitpath.sitevisit.requests.ItemReminder;
import de.pitpath.sitevisit.requests.PhotoDetailRequest;
import de.pitpath.sitevisit.pipeline.PipelineModels.ProjectFeature;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import de.pitpath.sitevisit.services.VisitChecklistService;
import de.pitpath.sitevisit.services.VisitOverrideService;
import de.pitpath.sitevisit.services.VisitFollowUpService;
import de.pitpath.sitevisit.services.VoiceChecklist;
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

    private final VisitChecklistService checklist;
    private final VisitOverrideService answers;
    private final VisitFollowUpService followUp;
    private final VoiceChecklist voice;

    @GetMapping("/voice-count")
    public long voiceCount(@PathVariable UUID visitId) {
        return voice.brief(visitId).fields().stream().filter(field -> field.answer() == null).count();
    }

    @GetMapping("/checklist")
    @Operation(summary = "Get the visit checklist with evidence and completion")
    public VisitChecklistResponse checklist(@PathVariable UUID visitId) {
        return checklist.checklist(visitId);
    }

    @GetMapping("/checklist/export")
    @Operation(summary = "Export the filled checklist in visualizer format")
    public FilledChecklist export(@PathVariable UUID visitId) {
        return checklist.exportChecklist(visitId);
    }

    @PutMapping("/photos/{photoId}/details/{kind}")
    @Operation(summary = "Confirm, correct or dismiss a photo detail without changing checklist answers")
    public VisitChecklistResponse reviewDetail(@PathVariable UUID visitId, @PathVariable UUID photoId,
                                               @PathVariable ProjectFeature kind,
                                               @Valid @RequestBody PhotoDetailRequest request) {
        return checklist.reviewDetail(visitId, photoId, kind, request);
    }

    @PutMapping("/items/{itemId}/reminder")
    @Operation(summary = "Mark a field for follow-up without locking or answering it")
    public VisitChecklistResponse remind(@PathVariable UUID visitId, @PathVariable String itemId,
                                         @Valid @RequestBody ItemReminder reminder) {
        return answers.remind(visitId, itemId, reminder);
    }

    @DeleteMapping("/items/{itemId}/reminder")
    @Operation(summary = "Clear a follow-up without changing the answer")
    public VisitChecklistResponse clearReminder(@PathVariable UUID visitId, @PathVariable String itemId) {
        return answers.remind(visitId, itemId, null);
    }

    @PatchMapping("/items/{itemId}")
    @Operation(summary = "Save and lock an operator answer")
    public VisitChecklistResponse override(@PathVariable UUID visitId, @PathVariable String itemId,
                                           @Valid @RequestBody ItemOverrideRequest request) {
        return answers.override(visitId, itemId, request);
    }

    @DeleteMapping("/items/{itemId}")
    @Operation(summary = "Unlock an answer and restore its value before operator edits")
    public VisitChecklistResponse restore(@PathVariable UUID visitId, @PathVariable String itemId) {
        return answers.restore(visitId, itemId);
    }

    @PostMapping("/follow-up")
    @Operation(summary = "Draft a follow-up about missing visit evidence")
    public FollowUpDraft followUp(@PathVariable UUID visitId, @Valid @RequestBody(required = false) FollowUpRequest request) {
        return followUp.followUp(visitId, request == null ? new FollowUpRequest(null, null, null, null, false) : request);
    }
}
