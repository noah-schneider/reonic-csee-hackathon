package de.pitpath.sitevisit.upsell;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/**
 * The rules table in {@code upsell/upsell-rules.json}: named facts over the checklist and photo findings, and the
 * offers they unlock. Prices are placeholders until an installer confirms them.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UpsellRules(
        String asOf,
        boolean placeholder,
        String currency,
        Text priceNote,
        Map<String, List<Condition>> facts,
        List<Offer> offers
) {
    public static final String RESOURCE = "/upsell/upsell-rules.json";

    public static UpsellRules load(ObjectMapper mapper) {
        try (InputStream in = UpsellRules.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("Missing " + RESOURCE);
            UpsellRules rules = mapper.readValue(in, UpsellRules.class);
            rules.check();
            return rules;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + RESOURCE, e);
        }
    }

    public Offer offer(String id) {
        return offers.stream().filter(offer -> offer.id().equals(id)).findFirst().orElse(null);
    }

    /** Fails fast on references to unknown facts so a typo in the table cannot silently disable an offer. */
    void check() {
        for (var entry : facts.entrySet()) {
            for (Condition condition : entry.getValue()) {
                if (condition.fact() != null) requireFact(condition.fact(), entry.getKey());
                if (condition.allFacts() != null) condition.allFacts().forEach(fact -> requireFact(fact, entry.getKey()));
            }
        }
        for (Offer offer : offers) {
            if (offer.price() == null || (offer.price().oneOff() == null && offer.price().monthly() == null)) {
                throw new IllegalStateException("Offer " + offer.id() + " needs a one-off or monthly price");
            }
            offer.requires().forEach(fact -> requireFact(fact, offer.id()));
            offer.requiresAny().forEach(fact -> requireFact(fact, offer.id()));
            offer.excludes().forEach(fact -> requireFact(fact, offer.id()));
            offer.support().forEach(support -> requireFact(support.fact(), offer.id()));
        }
    }

    private void requireFact(String fact, String where) {
        if (!facts.containsKey(fact)) throw new IllegalStateException("Unknown upsell fact " + fact + " in " + where);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Text(String en, String de) {
        public String in(String language) {
            return "de".equals(language) && de != null ? de : en;
        }
    }

    /**
     * One way a fact can hold. Exactly one of {@code scope}, {@code item}, {@code text}, {@code year},
     * {@code fact} or {@code allFacts} is set.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Condition(
            List<String> scope,
            String item,
            Boolean filled,
            List<String> options,
            String text,
            List<String> in,
            Boolean negation,
            String year,
            Integer olderThan,
            String fact,
            List<String> allFacts
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Offer(
            String id,
            Text name,
            Text description,
            Price price,
            boolean service,
            boolean alwaysAvailable,
            List<String> requires,
            List<String> requiresAny,
            List<String> excludes,
            List<Support> support
    ) {
        public Offer {
            requires = requires == null ? List.of() : requires;
            requiresAny = requiresAny == null ? List.of() : requiresAny;
            excludes = excludes == null ? List.of() : excludes;
            support = support == null ? List.of() : support;
        }
    }

    /** Ranges are [low, high] in whole euros. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Price(List<Integer> oneOff, List<Integer> monthly, Text suffix) {
        public int oneOffLow() { return oneOff == null ? 0 : oneOff.get(0); }
        public int oneOffHigh() { return oneOff == null ? 0 : oneOff.get(oneOff.size() - 1); }
        public int monthlyLow() { return monthly == null ? 0 : monthly.get(0); }
        public int monthlyHigh() { return monthly == null ? 0 : monthly.get(monthly.size() - 1); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Support(String fact, int strength, Text reason) {}
}
