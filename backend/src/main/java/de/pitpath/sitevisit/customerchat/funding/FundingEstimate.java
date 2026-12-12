package de.pitpath.sitevisit.customerchat.funding;

/** Result of a funding estimate. {@code ineligibleReason} is set when no grant is expected. */
public record FundingEstimate(
        boolean eligible,
        String ineligibleReason,
        int basePercent,
        int climatePercent,
        int incomePercent,
        int capPercent,
        int percent,
        int costEur,
        boolean costAssumed,
        int costCapEur,
        int eligibleCostEur,
        int amountEur,
        boolean permitUnconfirmed
) {
    public static FundingEstimate ineligible(String reason) {
        return new FundingEstimate(false, reason, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, false);
    }
}
