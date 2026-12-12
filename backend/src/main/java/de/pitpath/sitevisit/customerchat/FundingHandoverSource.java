package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.handover.HandoverModels.FundingTotal;
import de.pitpath.sitevisit.handover.HandoverSources.FundingTotalSource;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The expected KfW grant for the planner handover: the total only, from the conversation row that the consultant
 * view already shows. It never reads {@code customer_funding_answers}, so no band, rate or answer can leak.
 */
@Component
public class FundingHandoverSource implements FundingTotalSource {

    static final String LABEL = "Expected KfW heat pump grant";

    private final CustomerConversationRepository conversations;

    public FundingHandoverSource(CustomerConversationRepository conversations) {
        this.conversations = conversations;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<FundingTotal> fundingTotal(UUID visitId) {
        return conversations.findByVisitIdOrderByCreatedAtDesc(visitId).stream()
                .filter(c -> c.isIncludeFunding()
                        && (c.getFundingStatus() == FundingStatus.COMPLETED || c.getFundingStatus() == FundingStatus.NOT_ELIGIBLE))
                .findFirst()
                .map(c -> new FundingTotal(c.getFundingStatus() == FundingStatus.COMPLETED && c.getFundingTotalEur() != null
                        ? c.getFundingTotalEur() : 0, LABEL));
    }
}
