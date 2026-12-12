package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.PixelStats;
import java.time.Instant;
import java.util.UUID;

public record VisitPhotoResponse(UUID id, String filename, String contentType, long sizeBytes, String sha256,
                                 Integer width, Integer height, String originalUrl, String thumbnailUrl,
                                 Instant analyzedAt, PhotoObservation observation, PixelStats quality,
                                 Instant qualityAcceptedAt) {
    public static VisitPhotoResponse from(VisitPhotoEntity entity, PhotoObservation observation, PixelStats quality) {
        String url = AppUrls.VISITS + "/" + entity.getVisitId() + "/photos/" + entity.getId() + "/content";
        return new VisitPhotoResponse(entity.getId(), entity.getFilename(), entity.getContentType(), entity.getSizeBytes(),
                entity.getSha256(), entity.getWidth(), entity.getHeight(), url,
                entity.getThumbnailKey() == null ? null : url + "?variant=thumb", entity.getAnalyzedAt(), observation, quality,
                entity.getQualityAcceptedAt());
    }
}
