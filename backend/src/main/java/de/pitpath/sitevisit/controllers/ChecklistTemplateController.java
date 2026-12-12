package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import de.pitpath.sitevisit.requests.ChecklistTemplateRequest;
import de.pitpath.sitevisit.responses.ChecklistTemplateResponse;
import de.pitpath.sitevisit.services.ChecklistTemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AppUrls.CHECKLISTS)
@RequiredArgsConstructor
@Tag(name = "Checklist templates")
public class ChecklistTemplateController {

    private final ChecklistTemplateService templates;

    @GetMapping({"", "/days/{day}"})
    @Operation(summary = "List checklist templates")
    public List<ChecklistTemplateResponse.Summary> list(@PathVariable(required = false) UUID day) {
        return templates.list(day).stream().map(ChecklistTemplateResponse.Summary::from).toList();
    }

    @GetMapping({"/{id}", "/days/{day}/{id}"})
    @Operation(summary = "Get a checklist template")
    public ChecklistTemplateResponse get(@PathVariable UUID id, @PathVariable(required = false) UUID day) {
        ChecklistTemplateEntity entity = templates.forSchedule(id, day);
        return ChecklistTemplateResponse.from(entity, templates.read(entity));
    }

    @PostMapping({"", "/days/{day}"})
    @Operation(summary = "Validate and create a checklist template")
    public ResponseEntity<ChecklistTemplateResponse> create(@Valid @RequestBody ChecklistTemplateRequest request,
                                                              @PathVariable(required = false) UUID day) {
        ChecklistTemplateEntity entity = templates.create(request.name(), request.checklist(), day);
        return ResponseEntity.created(AppUrls.location("checklists", entity.getId()))
                .body(ChecklistTemplateResponse.from(entity, templates.read(entity)));
    }
}
