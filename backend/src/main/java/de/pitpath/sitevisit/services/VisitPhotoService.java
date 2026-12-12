package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.PixelStats;
import de.pitpath.sitevisit.pipeline.PipelineModels.SeriesCheck;
import de.pitpath.sitevisit.pipeline.PipelineOrchestrator;
import de.pitpath.sitevisit.pipeline.spi.PhotoPreProcessor;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.requests.PhotoMarksRequest;
import de.pitpath.sitevisit.requests.PhotoMarksRequest.Mark;
import de.pitpath.sitevisit.responses.VisitPhotoResponse;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
public class VisitPhotoService {
    private final VisitRepository visits;
    private final VisitPhotoRepository photos;
    private final VisitFiles files;
    private final ImageThumbnailService images;
    private final VisitJson json;
    private final PhotoPreProcessor preProcessor;
    private final PipelineOrchestrator pipeline;

    @Transactional
    public VisitPhotoResponse uploadPhoto(UUID id, String filename, String mime, byte[] bytes, boolean updateChecklist) {
        return uploadPhoto(id, filename, mime, bytes, updateChecklist, null);
    }

    @Transactional
    public VisitPhotoResponse uploadPhoto(UUID id, String filename, String mime, byte[] bytes, boolean updateChecklist,
                                           String sourceFilename) {
        VisitEntity visit = visits.lock(id);
        String safeName = VisitFiles.requireFilename(filename);
        if (visit.photoLinks().containsKey(safeName)) {
            throw new ConflictException("This photo was removed from the visit. Use a new filename to upload it again.");
        }
        String label = sourceFilename == null || sourceFilename.isBlank() ? null
                : VisitFiles.requireFilename(sourceFilename.strip());
        if (visit.photoLinks().entrySet().stream().anyMatch(link -> !link.getValue().isEmpty()
                && (link.getKey().equalsIgnoreCase(safeName) || link.getKey().equalsIgnoreCase(label)))) {
            throw new ConflictException("This name still links to another visit photo. Choose a new filename.");
        }
        if (mime == null || !mime.matches("image/[a-zA-Z0-9.+-]{1,120}") || bytes.length == 0) {
            throw new BadRequestException("Upload a nonempty image with an image content type");
        }
        String sha256 = images.sha256(bytes);
        Optional<VisitPhotoEntity> existing = photos.findByVisitIdAndFilename(id, safeName);
        if (existing.isPresent()) {
            if (sha256.equals(existing.get().getSha256())) return photoResponse(existing.get());
            throw new ConflictException("A different photo already uses this filename");
        }

        ImageThumbnailService.ImageMetadata image = images.inspectAndThumbnail(bytes);
        if (image.width() == null || image.thumbnailJpeg() == null) {
            throw new BadRequestException("Could not decode the photo. Upload a JPEG or PNG image");
        }
        String key = id + "/photos/" + UUID.randomUUID();
        files.store(key, bytes, mime);
        files.store(key + "-thumb", image.thumbnailJpeg(), "image/jpeg");
        var entity = new VisitPhotoEntity();
        entity.setVisitId(id);
        entity.setFilename(safeName);
        entity.setSourceFilename(label);
        entity.setContentType(mime);
        entity.setSizeBytes(bytes.length);
        entity.setSha256(sha256);
        entity.setStorageKey(key);
        entity.setThumbnailKey(key + "-thumb");
        entity.setWidth(image.width());
        entity.setHeight(image.height());
        checkUpload(entity, bytes);
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        return photoResponse(photos.save(entity));
    }

    /** Recheck a stored original independently of uploads, synthesis and operator edits. */
    @Transactional
    public VisitPhotoResponse retryQuality(UUID visitId, UUID photoId) {
        visits.lock(visitId);
        var photo = photos.findByIdAndVisitId(photoId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        if (photo.getQualityJson() == null) {
            checkUpload(photo, files.read(photo.getStorageKey()));
        }
        return photoResponse(photo);
    }

    private void checkUpload(VisitPhotoEntity photo, byte[] bytes) {
        var input = new PhotoInput(photo.getId(), photo.getFilename(), photo.getContentType(),
                photo.getSha256(), () -> bytes, null);
        PixelStats stats;
        try {
            stats = preProcessor.preProcess(List.of(input)).get(input.filename());
        } catch (RuntimeException e) {
            // Keep the accepted file. A missing result is retryable, never a pass.
            log.warn("Upload quality check failed ({})", e.getClass().getSimpleName());
            return;
        }
        if (stats == null) return;
        var match = photos.findFirstByVisitIdAndSha256OrderByCreatedAtAsc(photo.getVisitId(), photo.getSha256())
                .filter(p -> !p.getFilename().equals(photo.getFilename()));
        if (match.isPresent()) {
            stats = new PixelStats(stats.width(), stats.height(), stats.sharpnessScore(), stats.meanBrightness(),
                    stats.dHashHex(), stats.likelyBlurry(), stats.likelyDark(), match.get().getFilename(), true);
        }
        photo.setQualityJson(json.write(stats));
    }

    /** "Use anyway": keep a photo despite its quality warning, or show the warning again. */
    @Transactional
    public VisitPhotoResponse reviewPhoto(UUID visitId, UUID photoId, boolean accepted) {
        visits.lock(visitId);
        var photo = photos.findByIdAndVisitId(photoId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        photo.setQualityAcceptedAt(accepted ? Instant.now() : null);
        return photoResponse(photos.save(photo));
    }

    public List<VisitPhotoResponse> listPhotos(UUID id) {
        visits.require(id);
        return responses(id);
    }

    List<VisitPhotoResponse> responses(UUID id) {
        return photos.findByVisitIdOrderByFilenameAsc(id).stream().map(this::photoResponse).toList();
    }

    public PhotoContent photoContent(UUID id, UUID photoId, String variant) {
        VisitPhotoEntity photo = photos.findByIdAndVisitId(photoId, id)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        return switch (variant) {
            case "original" -> new PhotoContent(photo.getSha256(), photo.getContentType(), photo.getStorageKey());
            case "thumb" -> {
                if (photo.getThumbnailKey() == null) throw new ResourceNotFoundException("Photo thumbnail not found");
                yield new PhotoContent(photo.getSha256(), "image/jpeg", photo.getThumbnailKey());
            }
            default -> throw new BadRequestException("Photo variant must be original or thumb");
        };
    }

    public byte[] readPhoto(PhotoContent content) {
        return files.read(content.key());
    }

    @Transactional
    public VisitPhotoResponse saveMarks(UUID visitId, UUID photoId, PhotoMarksRequest request) {
        visits.lock(visitId);
        var photo = photos.findByIdAndVisitId(photoId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        if (!request.marks().stream().allMatch(Mark::withinPhoto)) {
            throw new BadRequestException("Choose a non-empty area entirely inside the photo");
        }
        // Repeating a completed write is safe, even after a lost response.
        if (marks(photo).equals(request.marks())) return photoResponse(photo);
        if (photo.getMarksVersion() != request.expectedVersion()) {
            throw new ConflictException("Another operator changed these marks. Reload the photo before editing.");
        }
        photo.setMarksJson(request.marks().isEmpty() ? null : json.write(request.marks()));
        photo.setMarksVersion(photo.getMarksVersion() + 1);
        return photoResponse(photo);
    }

    private List<Mark> marks(VisitPhotoEntity photo) {
        var marks = json.read(photo.getMarksJson(), Mark[].class);
        return marks == null ? List.of() : List.of(marks);
    }

    private VisitPhotoResponse photoResponse(VisitPhotoEntity photo) {
        return VisitPhotoResponse.from(photo, json.read(photo.getObservationJson(), PhotoObservation.class),
                json.read(photo.getQualityJson(), PixelStats.class), json.read(photo.getSeriesCheckJson(), SeriesCheck.class), marks(photo));
    }

    public record PhotoContent(String sha256, String contentType, String key) {}
}
