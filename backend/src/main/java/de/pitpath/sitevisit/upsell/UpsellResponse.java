package de.pitpath.sitevisit.upsell;

import com.fasterxml.jackson.annotation.JsonInclude;
import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import java.util.List;

/** Additional offers for one visit, best first, with the consultant's decisions and the price summary. */
public record UpsellResponse(
        String asOf,
        boolean placeholder,
        String currency,
        Localized priceNote,
        List<Offer> offers,
        Summary summary
) {
    public record Localized(String en, String de) {}

    /** A [low, high] range in whole euros. */
    public record Range(int low, int high) {}

    /**
     * @param suggested false when the consultant added or acted on an offer that the current checklist no longer
     *                  supports; it stays listed so the decision is not lost
     * @param strength  3 customer asked, 2 seen in a photo or stated fact, 1 inferred from the project, 0 service
     * @param interested yes, no or null
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Offer(
            String id,
            Localized name,
            Localized description,
            Localized reason,
            List<Evidence> evidence,
            int strength,
            boolean service,
            boolean suggested,
            Range oneOff,
            Range monthly,
            Localized priceSuffix,
            boolean mentioned,
            String interested,
            boolean dismissed
    ) {}

    /**
     * Totals over the offers marked "interested: yes" and not dismissed. {@code text} is a short preliminary note the
     * consultant can read out or send; null while nothing is marked.
     */
    public record Summary(int interestedCount, Range oneOff, List<MonthlyLine> monthly, Localized text) {}

    public record MonthlyLine(String id, Localized name, Range perMonth) {}
}
