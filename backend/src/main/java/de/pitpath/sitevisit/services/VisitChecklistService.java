package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.pipeline.RoofPitch;
import de.pitpath.sitevisit.pipeline.PipelineModels.ProjectFeature;
import de.pitpath.sitevisit.checklist.PhotoDetail;
import de.pitpath.sitevisit.requests.PhotoDetailRequest;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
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

    @Transactional
    public VisitChecklistResponse reviewDetail(UUID id, UUID photoId, ProjectFeature kind, PhotoDetailRequest request) {
        VisitEntity visit = visits.lock(id);
        var before = checklist(visit);
        if (before.photos().stream().noneMatch(photo -> photo.id().equals(photoId))) {
            throw new ResourceNotFoundException("Photo not found in this visit.");
        }
        var detail = before.photoDetails().stream()
                .filter(row -> row.photoId().equals(photoId) && row.kind() == kind).findFirst()
                .orElseThrow(() -> new ConflictException("This suggestion has changed. Check the photo again."));
        var state = request.action() == PhotoDetailRequest.Action.DISMISS
                ? PhotoDetail.State.DISMISSED : PhotoDetail.State.CONFIRMED;
        String value = request.value() == null ? detail.value() : request.value().strip();
        if (value.isBlank() || value.chars().anyMatch(Character::isISOControl)
                || (state == PhotoDetail.State.DISMISSED && request.value() != null)) {
            throw new BadRequestException("Enter a short description on one line.");
        }
        if (!detail.version().equals(request.expectedVersion())) {
            // A retry is safe only when the explicit edit has already been saved.
            if (request.value() != null && detail.state() == state && detail.value().equals(value)) return before;
            throw new ConflictException("This detail has changed. Check the photo again.");
        }
        if (detail.state() == state && detail.value().equals(value)) return before;
        var reviews = new ArrayList<>(visit.detailReviews());
        reviews.removeIf(row -> row.photoId().equals(photoId) && row.kind() == kind);
        reviews.add(detail.reviewed(value, state));
        visit.setPhotoDetailReviews(reviews);
        visits.saveAndFlush(visit);
        return checklist(visit);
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
        var fields = engine.indexById(checklist);
        fields.forEach((id, field) -> {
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
        var hidden = engine.hiddenItemIds(checklist, fill);
        var details = PhotoDetail.forChecklist(fields.values(), hidden, fill.items(), responses, visit.detailReviews());
        return new VisitChecklistResponse(ChecklistTemplateResponse.Summary.from(entity), checklist, fill.items(),
                Map.copyOf(locked), visit.reminders(), hidden, responses, details, visit.photoLinks(), fill.flags(),
                engine.computeStats(checklist, fill), !model.isConfigured(),
                options.questions(), options.siteChecks());
    }
}
