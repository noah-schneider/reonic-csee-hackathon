package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "customer_conversations")
public class CustomerConversationEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private ConversationStatus status;

    @Column(name = "language", nullable = false, length = 8)
    private String language;

    @Column(name = "channel", nullable = false, length = 32)
    private String channel;

    @Column(name = "customer_phone", length = 32)
    private String customerPhone;

    @Column(name = "include_funding", nullable = false)
    private boolean includeFunding;

    /** NONE, HEAT_PUMP (ask KfW 458 questions) or PV_ONLY (send the PV note only). */
    @Column(name = "funding_mode", nullable = false, length = 16)
    private String fundingMode = "NONE";

    @Enumerated(EnumType.STRING)
    @Column(name = "funding_status", nullable = false, length = 16)
    private FundingStatus fundingStatus = FundingStatus.NOT_REQUESTED;

    @Column(name = "funding_step", length = 32)
    private String fundingStep;

    @Column(name = "funding_retries", nullable = false)
    private int fundingRetries;

    /** The only funding result the consultant may see. */
    @Column(name = "funding_total_eur")
    private Integer fundingTotalEur;

    @Column(name = "planned_cost_eur")
    private Integer plannedCostEur;

    @Column(name = "topics_json", nullable = false, columnDefinition = "TEXT")
    private String topicsJson;

    @Column(name = "follow_up_rounds", nullable = false)
    private int followUpRounds;

    @Column(name = "draft_message", columnDefinition = "TEXT")
    private String draftMessage;

    @Column(name = "source_filename")
    private String sourceFilename;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public boolean german() {
        return !"en".equals(language);
    }
}
