package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.IndexedItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.ValidationIssue;
import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.requests.ItemReminder;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.repositories.ItemOverrideRepository;
import de.pitpath.sitevisit.repositories.PipelineRunRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.requests.ItemOverrideRequest;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VisitOverrideService {
    private final VisitRepository visits;
    private final ChecklistTemplateService templates;
    private final VisitJson json;
    private final ItemOverrideRepository overrides;
    private final ChecklistEngine engine;
    private final OperatorEvidence evidence;
    private final VisitChecklistState state;
    private final PipelineRunRepository runs;
    private final VisitChecklistService checklistView;
    private final VisitPhotoRepository photos;

    @Transactional
    public VisitChecklistResponse remind(UUID id, String itemId, ItemReminder reminder) {
        VisitEntity visit = visits.lock(id);
        var template = templates.read(templates.get(visit.getChecklistTemplateId()));
        var indexed = engine.indexById(template).get(itemId);
        if (indexed == null || !indexed.item().isFillable()) {
            throw new ResourceNotFoundException("Fillable checklist item not found");
        }
        if (reminder != null) {
            if (reminder.reason() == ItemReminder.Reason.CHECK_PHOTO && reminder.photo() == null) {
                throw new BadRequestException("Choose a photo to check");
            }
            if (reminder.photo() != null && photos.findByVisitIdAndFilename(id, reminder.photo()).isEmpty()) {
                throw new BadRequestException("Choose a photo from this visit");
            }
        }
        visit.remind(itemId, reminder);
        return checklistView.checklist(visit);
    }

    @Transactional
    public VisitChecklistResponse override(UUID id, String itemId, ItemOverrideRequest request) {
        VisitEntity visit = visits.lock(id);
        Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
        IndexedItem indexed = engine.indexById(checklist).get(itemId);
        if (indexed == null || !indexed.item().isFillable()) throw new ResourceNotFoundException("Fillable checklist item not found");
        FilledItem value = request.toItem();
        FilledChecklist single = new FilledChecklist(Map.of(itemId, value), List.of());
        List<ValidationIssue> errors = engine.validateFill(checklist, single).stream()
                .filter(issue -> "error".equals(issue.level())).toList();
        if (!errors.isEmpty()) throw new BadRequestException("Invalid checklist answer. " + errors);
        evidence.validate(id, indexed.item(), value);
        ItemOverrideEntity entry = overrides.findByVisitIdAndItemId(id, itemId).orElseGet(ItemOverrideEntity::new);
        if (entry.getId() == null) {
            entry.setOriginalItemJson(json.write(json.filled(visit.getFilledChecklistJson()).items().get(itemId)));
        }
        entry.setVisitId(id);
        entry.setItemId(itemId);
        entry.setLocked(true);
        entry.setVoiceTurn(null);
        entry.setValueJson(json.write(value.value()));
        entry.setStatus(value.status().wire());
        entry.setEvidenceJson(value.evidence() == null ? null : json.write(value.evidence()));
        entry.setNote(value.note());
        overrides.saveAndFlush(entry);
        if (value.status() == FillStatus.FILLED) visit.remind(itemId, null);
        FilledChecklist updated = state.apply(checklist, json.filled(visit.getFilledChecklistJson()), state.locked(id));
        visit.setFilledChecklistJson(json.write(updated));
        visits.save(visit);
        return checklistView.checklist(visit);
    }

    @Transactional
    public VisitChecklistResponse restore(UUID id, String itemId) {
        VisitEntity visit = visits.lock(id);
        var existing = overrides.findByVisitIdAndItemId(id, itemId);
        if (existing.isEmpty()) return checklistView.checklist(visit);
        if (runs.existsByVisitIdAndStatusIn(id, List.of(RunStatus.QUEUED, RunStatus.RUNNING))) {
            throw new ConflictException("Wait for the current run to finish before restoring the visit answer");
        }
        ItemOverrideEntity entry = existing.get();
        if (entry.getOriginalItemJson() == null) throw new ConflictException("Original answer unavailable");
        FilledItem original = json.read(entry.getOriginalItemJson(), FilledItem.class);
        Checklist template = templates.read(templates.get(visit.getChecklistTemplateId()));
        FilledChecklist current = json.filled(visit.getFilledChecklistJson());
        Map<String, FilledItem> items = new LinkedHashMap<>(current.items());
        if (original == null) items.remove(itemId);
        else items.put(itemId, original);
        overrides.delete(entry);
        overrides.flush();
        visit.setFilledChecklistJson(json.write(state.apply(template, new FilledChecklist(items, current.flags()), state.locked(id))));
        visits.save(visit);
        return checklistView.checklist(visit);
    }
}
