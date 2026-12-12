package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.pipeline.RoofPitch;
import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.repositories.ItemOverrideRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.responses.ChecklistTemplateResponse;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import de.pitpath.sitevisit.responses.VisitPhotoResponse;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VisitChecklistService {
    private final VisitRepository visits;
    private final ChecklistTemplateService templates;
    private final VisitJson json;
    private final ItemOverrideRepository overrides;
    private final ChecklistEngine engine;
    private final VisitPhotoService photos;
    private final VisitFollowUpService followUp;
    private final OpenAiProperties model;

    public FilledChecklist exportChecklist(UUID id) {
        return json.filled(visits.require(id).getFilledChecklistJson());
    }

    @Transactional(readOnly = true)
    public VisitChecklistResponse checklist(UUID id) {
        return checklist(visits.require(id));
    }

    VisitChecklistResponse checklist(VisitEntity visit) {
        ChecklistTemplateEntity entity = templates.get(visit.getChecklistTemplateId());
        Checklist checklist = templates.read(entity);
        FilledChecklist fill = json.filled(visit.getFilledChecklistJson());
        Map<String, VisitChecklistResponse.LockedOverride> locked = new LinkedHashMap<>();
        overrides.findByVisitId(visit.getId()).stream().filter(ItemOverrideEntity::isLocked).forEach(override ->
                locked.put(override.getItemId(), new VisitChecklistResponse.LockedOverride(true, override.getUpdatedAt(),
                        json.read(override.getOriginalItemJson(), FilledItem.class))));
        // Old runs may have persisted a bare number. Only adapt the view,
        // keeping the recorded run, operator decisions and audit data intact.
        var items = new LinkedHashMap<>(fill.items());
        engine.indexById(checklist).forEach((id, field) -> {
            if (!RoofPitch.matches(field.item())) return;
            if (locked.containsKey(id)) {
                locked.computeIfPresent(id, (key, edit) -> new VisitChecklistResponse.LockedOverride(
                        edit.locked(), edit.updatedAt(), RoofPitch.review(edit.original(), citation -> true)));
            } else {
                items.computeIfPresent(id, (key, answer) -> RoofPitch.review(answer, citation -> true));
            }
        });
        fill = new FilledChecklist(items, fill.flags());
        List<VisitPhotoResponse> responses = photos.responses(visit.getId());
        var options = followUp.options(visit, checklist, fill);
        return new VisitChecklistResponse(ChecklistTemplateResponse.Summary.from(entity), checklist, fill.items(),
                Map.copyOf(locked), visit.reminders(), engine.hiddenItemIds(checklist, fill), responses, visit.photoLinks(), fill.flags(),
                engine.computeStats(checklist, fill), !model.isConfigured(),
                options.questions(), options.siteChecks());
    }
}
