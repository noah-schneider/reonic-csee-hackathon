package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.handover.HandoverModels.FloorPlan;
import de.pitpath.sitevisit.handover.HandoverModels.FundingTotal;
import de.pitpath.sitevisit.handover.HandoverModels.OfferInterest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Optional handover sections that other features fill in. Register a Spring bean implementing one of these
 * interfaces and its section appears in the summary and PDF. Without a bean, the section is left out.
 */
public final class HandoverSources {

    private HandoverSources() {}

    /** All plans of the visit, oldest first. */
    public interface FloorPlanSource {
        List<FloorPlan> floorPlans(UUID visitId);
    }

    public interface OfferInterestSource {
        List<OfferInterest> offers(UUID visitId);
    }

    /** Return the expected total only. The handover never shows how it is made up. */
    public interface FundingTotalSource {
        Optional<FundingTotal> fundingTotal(UUID visitId);
    }
}
