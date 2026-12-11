package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.entities.VisitEntity;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record VisitResponse(UUID id, UUID checklistTemplateId, String title, LocalDate visitDate,
                            String customerName, String address, String notes, UUID latestRunId,
                            Instant createdAt, Instant updatedAt) {
    public static VisitResponse from(VisitEntity entity) {
        return new VisitResponse(entity.getId(), entity.getChecklistTemplateId(), entity.getTitle(), entity.getVisitDate(),
                entity.getCustomerName(), entity.getAddress(), entity.getNotes(), entity.getLatestRunId(),
                entity.getCreatedAt(), entity.getUpdatedAt());
    }
}
