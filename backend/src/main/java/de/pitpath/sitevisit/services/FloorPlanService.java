package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.entities.VisitFloorPlanEntity;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.repositories.VisitFloorPlanRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.responses.VisitFloorPlanResponse;
import de.pitpath.sitevisit.storage.ContentStorageService;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Floor plans and sketches of a visit. They are stored next to the visit media but in their
 * own table, so the photo analysis pipeline and checklist evidence never include them.
 */
@Service
@RequiredArgsConstructor
public class FloorPlanService {

    private static final Logger log = LoggerFactory.getLogger(FloorPlanService.class);
    private final VisitRepository visits;
    private final VisitFloorPlanRepository floorPlans;
    private final ContentStorageService storage;
    private final ImageThumbnailService images;

    public List<VisitFloorPlanResponse> list(UUID visitId) {
        if (!visits.existsById(visitId)) throw new ResourceNotFoundException("Visit not found");
        return floorPlans.findByVisitIdOrderByCreatedAtAsc(visitId).stream().map(VisitFloorPlanResponse::from).toList();
    }

    @Transactional
    public VisitFloorPlanResponse upload(UUID visitId, String filename, byte[] bytes) {
        visits.findForUpdate(visitId).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
        FloorPlanFiles.Inspected file = FloorPlanFiles.inspect(bytes);
        String sha256 = images.sha256(bytes);
        // A retried upload of the same file returns the plan that is already saved.
        var existing = floorPlans.findFirstByVisitIdAndSha256(visitId, sha256);
        if (existing.isPresent()) return VisitFloorPlanResponse.from(existing.get());

        String key = visitId + "/floor-plans/" + UUID.randomUUID();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) deleteObject(key);
            }
        });
        storage.put(key, bytes, file.contentType());
        var entity = new VisitFloorPlanEntity();
        entity.setVisitId(visitId);
        entity.setFilename(filename(filename, file.contentType()));
        entity.setContentType(file.contentType());
        entity.setSizeBytes(bytes.length);
        entity.setSha256(sha256);
        entity.setStorageKey(key);
        entity.setWidth(file.width());
        entity.setHeight(file.height());
        return VisitFloorPlanResponse.from(floorPlans.save(entity));
    }

    public VisitFloorPlanEntity get(UUID visitId, UUID planId) {
        return floorPlans.findByIdAndVisitId(planId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Floor plan not found"));
    }

    public byte[] read(VisitFloorPlanEntity plan) {
        return storage.get(plan.getStorageKey());
    }

    @Transactional
    public void delete(UUID visitId, UUID planId) {
        visits.findForUpdate(visitId).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
        VisitFloorPlanEntity plan = get(visitId, planId);
        floorPlans.delete(plan);
        String key = plan.getStorageKey();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteObject(key);
            }
        });
    }

    static String filename(String filename, String contentType) {
        if (filename == null || filename.isBlank()) return "floor-plan." + FloorPlanFiles.extension(contentType);
        if (filename.length() > 240 || filename.startsWith(".") || filename.contains("/") || filename.contains("\\")
                || filename.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestException("Invalid upload filename");
        }
        return filename;
    }

    private void deleteObject(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("Could not remove a stored floor plan: {}", e.getClass().getSimpleName());
        }
    }
}
