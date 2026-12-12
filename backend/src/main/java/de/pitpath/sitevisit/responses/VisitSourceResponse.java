package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import java.time.Instant;
import java.util.UUID;

public record VisitSourceResponse(UUID id, SourceType sourceType, String filename, String contentType,
                                   String sha256, Instant createdAt, TranscriptDocument transcript, String text,
                                   String photoFilename) {
    public static VisitSourceResponse from(VisitSourceEntity entity, TranscriptDocument transcript) {
        return new VisitSourceResponse(entity.getId(), entity.getSourceType(), entity.getFilename(), entity.getContentType(),
                entity.getSha256(), entity.getCreatedAt(), transcript, entity.getExtractedText(), entity.getPhotoFilename());
    }
}
