package de.pitpath.sitevisit.handover;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.handover.HandoverModels.Link;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

/** Paperwork rules from {@code handover/paperwork-rules.json}. Data only, so the rules can be checked and updated. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PaperworkRules(String asOf, boolean needsFinalCheck, String note, List<Block> blocks) {

    public static final String RESOURCE = "/handover/paperwork-rules.json";

    public static PaperworkRules load(ObjectMapper mapper) {
        try (InputStream in = PaperworkRules.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("Missing " + RESOURCE);
            return mapper.readValue(in, PaperworkRules.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Block(String id, String title, String summary, List<String> scopes, List<Link> sources,
                        List<Group> groups) {
        public boolean appliesTo(String scope) {
            return scopes == null || scopes.contains(scope);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Group(String title, List<Entry> entries) {}

    /**
     * One to-do or form field. {@code check} marks a to-do the checklist can confirm, {@code field} a value the
     * checklist can prefill. Without either, the entry is a to-do that stays open until someone does it.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Entry(String id, String label, String detail, List<String> scopes, Check check, Field field,
                        boolean customer, String de, String phase) {
        public boolean appliesTo(String scope) {
            return scopes == null || scopes.contains(scope);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Check(List<String> items, List<String> parts, List<String> photos) {}

    /**
     * Exactly one source is set: a visit property, checklist answers (optionally with detail answers), a meter
     * reading from the photos of the given fields, the main fuse, a planned device, or "from planning".
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Field(String visit, List<String> items, List<String> details, List<String> reading, String match,
                        List<String> photos, boolean fuse, String planned, boolean planning) {}
}
