package de.pitpath.sitevisit.handover;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Everything the planner sees in the handover summary, link and PDF. Optional sections are null or empty. */
public final class HandoverModels {

    private HandoverModels() {}

    /**
     * Where a value comes from. Only CUSTOMER values are marked "reported by customer": technical values the
     * customer said that nobody measured, photographed or confirmed ({@link CustomerReported}). Anything else the
     * customer said, such as wishes, plans and personal details, is CONVERSATION and carries no marker.
     */
    public enum Origin { PHOTO, CONSULTANT, CUSTOMER, CONVERSATION, DOCUMENT, OPERATOR, VISIT }

    public enum Owner { CUSTOMER, CONSULTANT, PLANNER, INSTALLER }

    public enum EntryStatus { DONE, CHECK, MISSING }

    public record Handover(
            UUID visitId,
            Header header,
            List<FactGroup> facts,
            List<Risk> risks,
            List<Fact> access,
            List<Promise> promises,
            List<OpenPoint> openPoints,
            List<KeyPhoto> photos,
            List<FloorPlan> floorPlans,
            List<OfferInterest> offers,
            FundingTotal funding,
            Paperwork paperwork,
            Instant generatedAt
    ) {}

    public record Header(
            String title,
            String customerName,
            String address,
            LocalDate visitDate,
            String start,
            String end,
            String consultant,
            String scope,
            int completionPercent,
            int openRequiredTasks
    ) {
        public boolean pv() { return !"hp".equals(scope); }
        public boolean heatPump() { return !"pv".equals(scope); }
    }

    public record FactGroup(String title, List<Fact> facts) {}

    /** A checklist answer worth knowing. {@code evidence} names a photo or a short quote. */
    public record Fact(String itemId, String label, String value, Origin origin, String evidence) {
        public boolean reportedByCustomer() { return origin == Origin.CUSTOMER; }
    }

    /** level: high, medium or low. kind: flag, conflict, check or hazard. */
    public record Risk(String level, String kind, String title, String detail, String photo) {}

    public record Promise(Owner by, String text, Double timeSeconds) {}

    public record OpenPoint(String itemId, String title, Owner owner, String action) {}

    public record KeyPhoto(UUID photoId, String filename, String subject, String caption) {}

    /** Plugged in by the floor plan feature. The image is embedded as-is (SVG, PNG or JPEG). */
    public record FloorPlan(String caption, String contentType, @JsonIgnore byte[] image) {}

    /**
     * An offer the customer showed interest in, with rough guide prices in whole euros: a one-off range and/or a
     * monthly fee. Any of them can be null.
     */
    public record OfferInterest(String name, Integer fromEur, Integer toEur, Integer monthlyFromEur,
                                Integer monthlyToEur, String note) {}

    /** Funding is shown as a total only. Never rates, bonuses or personal details. */
    public record FundingTotal(Integer totalEur, String label) {}

    public record Paperwork(String asOf, String note, List<PaperworkBlock> blocks, String customerMessage) {}

    public record PaperworkBlock(String id, String title, String summary, List<Link> sources,
                                 List<PaperworkGroup> groups) {
        public long missing() {
            return groups.stream().flatMap(g -> g.entries().stream()).filter(e -> e.status() == EntryStatus.MISSING).count();
        }
    }

    public record PaperworkGroup(String title, List<PaperworkEntry> entries) {}

    /** value is what the checklist knows. detail says when or how. */
    public record PaperworkEntry(String id, String label, String value, EntryStatus status, String detail,
                                 boolean customerDocument, Origin origin) {
        public boolean reportedByCustomer() { return origin == Origin.CUSTOMER; }
    }

    public record Link(String label, String url) {}
}
