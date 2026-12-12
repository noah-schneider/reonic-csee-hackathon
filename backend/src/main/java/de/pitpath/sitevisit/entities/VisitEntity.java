package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import de.pitpath.sitevisit.requests.VisitDetails;
import de.pitpath.sitevisit.requests.ItemReminder;
import de.pitpath.sitevisit.checklist.PhotoDetail;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import de.pitpath.sitevisit.enums.Attendance;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "visits")
public class VisitEntity extends BaseEntity {

    @Column(name = "checklist_template_id", nullable = false)
    private UUID checklistTemplateId;

    @Column(name = "title", nullable = false)
    private String title;

    // Null is the shared operator schedule. Rehearsals use one isolated appointment list per link.
    @Column(name = "practice_day", updatable = false)
    private UUID practiceDay;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Attendance attendance = Attendance.PLANNED;

    @Column(name = "visit_date")
    private LocalDate visitDate;

    @Column(name = "customer_name")
    private String customerName;

    @Column(name = "address", length = 512)
    private String address;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private VisitDetails details;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "field_reminders", columnDefinition = "jsonb")
    private Map<String, ItemReminder> fieldReminders;

    // Only operator decisions live here. Suggestions belong to the photo analysis.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "photo_detail_reviews", columnDefinition = "jsonb")
    private List<PhotoDetail> photoDetailReviews;

    public List<PhotoDetail> detailReviews() {
        return photoDetailReviews == null ? List.of() : List.copyOf(photoDetailReviews);
    }

    // Keys keep an offline client from re-uploading a removed photo. A non-empty
    // value also resolves historical citations without rewriting a person's words.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "retired_photo_links", columnDefinition = "jsonb")
    private Map<String, String> retiredPhotoLinks;

    public Map<String, String> photoLinks() {
        return retiredPhotoLinks == null ? Map.of() : Map.copyOf(retiredPhotoLinks);
    }

    public Map<String, ItemReminder> reminders() {
        if (fieldReminders == null) return Map.of();
        var photoChecks = new LinkedHashMap<String, ItemReminder>();
        fieldReminders.forEach((field, reminder) -> {
            if (reminder != null && reminder.checksPhoto()) photoChecks.put(field, reminder);
        });
        return Map.copyOf(photoChecks);
    }

    public void remind(String field, ItemReminder reminder) {
        if (fieldReminders == null && reminder == null) return;
        var next = new LinkedHashMap<>(fieldReminders == null ? Map.<String, ItemReminder>of() : fieldReminders);
        if (reminder == null) next.remove(field);
        else next.put(field, reminder);
        fieldReminders = next;
    }

    @Column(name = "latest_run_id")
    private UUID latestRunId;

    @Column(name = "filled_checklist_json", columnDefinition = "TEXT")
    private String filledChecklistJson;
}
