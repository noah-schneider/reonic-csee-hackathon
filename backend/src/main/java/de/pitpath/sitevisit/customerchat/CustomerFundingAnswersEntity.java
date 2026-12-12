package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.customerchat.funding.*;
import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.*;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Private funding answers. Read only through {@link FundingBackOfficeService}. Income is a band. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "customer_funding_answers")
public class CustomerFundingAnswersEntity extends BaseEntity {

    @Column(name = "conversation_id", nullable = false, unique = true)
    private UUID conversationId;

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Enumerated(EnumType.STRING)
    @Column(name = "occupancy", length = 24)
    private Occupancy occupancy;

    @Enumerated(EnumType.STRING)
    @Column(name = "permit_older_than_5y", length = 8)
    private Answer permitOlderThan5y;

    @Column(name = "housing_units")
    private Integer housingUnits;

    @Enumerated(EnumType.STRING)
    @Column(name = "heating_type", length = 24)
    private HeatingType heatingType;

    @Column(name = "heating_age_years")
    private Integer heatingAgeYears;

    @Enumerated(EnumType.STRING)
    @Column(name = "heating_working", length = 8)
    private Answer heatingWorking;

    @Enumerated(EnumType.STRING)
    @Column(name = "income_band", length = 24)
    private IncomeBand incomeBand;

    @Enumerated(EnumType.STRING)
    @Column(name = "child_with_kindergeld", length = 8)
    private Answer childWithKindergeld;

    @Column(name = "estimate_percent")
    private Integer estimatePercent;

    @Column(name = "estimate_amount_eur")
    private Integer estimateAmountEur;

    @Column(name = "eligible_cost_eur")
    private Integer eligibleCostEur;

    @Column(name = "cost_assumed")
    private Boolean costAssumed;

    @Column(name = "rules_as_of", length = 16)
    private String rulesAsOf;

    public FundingAnswers answers() {
        return new FundingAnswers(occupancy, permitOlderThan5y, housingUnits, heatingType, heatingAgeYears,
                heatingWorking, incomeBand, childWithKindergeld);
    }

    public void answers(FundingAnswers a) {
        occupancy = a.occupancy();
        permitOlderThan5y = a.permitOlderThan5y();
        housingUnits = a.housingUnits();
        heatingType = a.heatingType();
        heatingAgeYears = a.heatingAgeYears();
        heatingWorking = a.heatingWorking();
        incomeBand = a.incomeBand();
        childWithKindergeld = a.childWithKindergeld();
    }

    /** Never print answers in logs. */
    @Override
    public String toString() {
        return "CustomerFundingAnswers[conversation=" + conversationId + "]";
    }
}
