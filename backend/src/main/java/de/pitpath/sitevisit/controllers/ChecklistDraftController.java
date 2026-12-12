package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.requests.ChecklistDraftRequest;
import de.pitpath.sitevisit.responses.ChecklistDraftResponse;
import de.pitpath.sitevisit.services.ChecklistDraftService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(AppUrls.CHECKLISTS)
public class ChecklistDraftController {
    private final ChecklistDraftService drafts;

    public ChecklistDraftController(ChecklistDraftService drafts) {
        this.drafts = drafts;
    }

    @PostMapping(value = "/draft", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Generate a checklist draft without saving it")
    public ChecklistDraftResponse draft(@Valid @RequestBody ChecklistDraftRequest request) {
        return drafts.draft(request.prompt());
    }

    @PostMapping(value = "/transcribe", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Transcribe up to 15 MiB of audio without saving it")
    public TranscriptionResponse transcribe(@RequestPart("file") MultipartFile file) {
        return new TranscriptionResponse(drafts.transcribe(file));
    }

    public record TranscriptionResponse(String text) {}
}
