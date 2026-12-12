package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.enums.Attendance;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.requests.VisitDetails;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record VisitResponse(UUID id, UUID checklistTemplateId, String title, LocalDate visitDate,
                            String customerName, String address, String notes, UUID latestRunId,
                            Instant createdAt, Instant updatedAt, VisitDetails details, Attendance attendance) {
    public static VisitResponse from(VisitEntity entity) {
        return new VisitResponse(entity.getId(), entity.getChecklistTemplateId(), entity.getTitle(), entity.getVisitDate(),
                entity.getCustomerName(), entity.getAddress(), entity.getNotes(), entity.getLatestRunId(),
                entity.getCreatedAt(), entity.getUpdatedAt(), entity.getDetails(), entity.getAttendance());
    }
}
