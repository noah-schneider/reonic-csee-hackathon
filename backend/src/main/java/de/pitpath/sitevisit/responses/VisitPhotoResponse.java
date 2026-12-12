package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.PixelStats;
import de.pitpath.sitevisit.pipeline.PipelineModels.SeriesCheck;
import de.pitpath.sitevisit.requests.PhotoMarksRequest.Mark;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record VisitPhotoResponse(UUID id, String filename, String contentType, long sizeBytes, String sha256,
                                 Integer width, Integer height, String originalUrl, String thumbnailUrl,
                                 Instant analyzedAt, PhotoObservation observation, PixelStats quality,
                                 SeriesCheck seriesCheck, String sourceFilename, long marksVersion, List<Mark> marks,
                                 Instant qualityAcceptedAt) {
    public static VisitPhotoResponse from(VisitPhotoEntity entity, PhotoObservation observation,
                                          PixelStats quality, SeriesCheck seriesCheck, List<Mark> marks) {
        String url = AppUrls.VISITS + "/" + entity.getVisitId() + "/photos/" + entity.getId() + "/content";
        return new VisitPhotoResponse(entity.getId(), entity.getFilename(), entity.getContentType(), entity.getSizeBytes(),
                entity.getSha256(), entity.getWidth(), entity.getHeight(), url,
                entity.getThumbnailKey() == null ? null : url + "?variant=thumb", entity.getAnalyzedAt(),
                observation, quality, seriesCheck, entity.getSourceFilename(), entity.getMarksVersion(), marks,
                entity.getQualityAcceptedAt());
    }
}
