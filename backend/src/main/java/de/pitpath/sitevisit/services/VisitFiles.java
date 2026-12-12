package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.repositories.VisitFloorPlanRepository;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitSourceRepository;
import de.pitpath.sitevisit.storage.ContentStorageService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@RequiredArgsConstructor
public class VisitFiles {
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final VisitFloorPlanRepository floorPlans;
    private final ContentStorageService storage;

    private static final Logger log = LoggerFactory.getLogger(VisitFiles.class);

    void deleteAfterCommit(UUID id) {
        List<String> keys = new ArrayList<>();
        photos.findByVisitIdOrderByFilenameAsc(id).forEach(photo -> {
            keys.add(photo.getStorageKey());
            if (photo.getThumbnailKey() != null) keys.add(photo.getThumbnailKey());
        });
        sources.findByVisitIdOrderByCreatedAtAsc(id).forEach(source -> {
            if (source.getStorageKey() != null) keys.add(source.getStorageKey());
        });
        floorPlans.findByVisitIdOrderByCreatedAtAsc(id).forEach(plan -> keys.add(plan.getStorageKey()));
        removeObjectsAfterCommit(keys);
    }

    void deletePhotoAfterCommit(String original, String thumbnail) {
        removeObjectsAfterCommit(thumbnail == null ? List.of(original) : List.of(original, thumbnail));
    }

    private void removeObjectsAfterCommit(List<String> keys) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                keys.forEach(VisitFiles.this::deleteObject);
            }
        });
    }

    static String requireFilename(String filename) {
        if (filename == null || filename.isBlank() || filename.length() > 240 || filename.startsWith(".")
                || filename.contains("/") || filename.contains("\\") || filename.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestException("Invalid upload filename");
        }
        return filename;
    }

    void store(String key, byte[] bytes, String type) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) deleteObject(key);
            }
        });
        storage.put(key, bytes, type);
    }

    private void deleteObject(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("Could not remove a stored visit file: {}", e.getClass().getSimpleName());
        }
    }

    byte[] read(String key) {
        return storage.get(key);
    }
}
