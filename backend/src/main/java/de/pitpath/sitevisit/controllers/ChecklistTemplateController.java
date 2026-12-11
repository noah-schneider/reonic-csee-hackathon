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

    @GetMapping
    @Operation(summary = "List checklist templates")
    public List<ChecklistTemplateResponse.Summary> list() {
        return templates.list().stream().map(ChecklistTemplateResponse.Summary::from).toList();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a checklist template")
    public ChecklistTemplateResponse get(@PathVariable UUID id) {
        ChecklistTemplateEntity entity = templates.get(id);
        return ChecklistTemplateResponse.from(entity, templates.read(entity));
    }

    @PostMapping
    @Operation(summary = "Validate and create a checklist template")
    public ResponseEntity<ChecklistTemplateResponse> create(@Valid @RequestBody ChecklistTemplateRequest request) {
        ChecklistTemplateEntity entity = templates.create(request.name(), request.checklist());
        return ResponseEntity.created(AppUrls.location("checklists", entity.getId()))
                .body(ChecklistTemplateResponse.from(entity, templates.read(entity)));
    }
}
