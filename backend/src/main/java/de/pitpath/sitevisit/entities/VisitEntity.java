package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import de.pitpath.sitevisit.requests.VisitDetails;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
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

    @Column(name = "latest_run_id")
    private UUID latestRunId;

    @Column(name = "filled_checklist_json", columnDefinition = "TEXT")
    private String filledChecklistJson;
}
