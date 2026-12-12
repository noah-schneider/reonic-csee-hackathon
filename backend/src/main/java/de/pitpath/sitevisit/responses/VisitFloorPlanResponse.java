package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.entities.VisitFloorPlanEntity;
import java.time.Instant;
import java.util.UUID;

/** {@code contentUrl} serves the original file with its own content type. */
public record VisitFloorPlanResponse(UUID id, String filename, String contentType, long sizeBytes, String sha256,
                                     Integer width, Integer height, String contentUrl, Instant createdAt) {
    public static VisitFloorPlanResponse from(VisitFloorPlanEntity entity) {
        String url = AppUrls.VISITS + "/" + entity.getVisitId() + "/floor-plans/" + entity.getId() + "/content";
        return new VisitFloorPlanResponse(entity.getId(), entity.getFilename(), entity.getContentType(),
                entity.getSizeBytes(), entity.getSha256(), entity.getWidth(), entity.getHeight(), url,
                entity.getCreatedAt());
    }
}
