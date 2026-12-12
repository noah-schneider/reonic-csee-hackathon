package de.pitpath.sitevisit.handover;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which values may carry "reported by customer": measurable or visible facts only, never wishes, plans,
 * personal details or notes. Loaded from {@code customer-reported.json}, the same list the app uses
 * ({@code frontend/src/customer_reported.rs} has a test that keeps both identical).
 */
public final class CustomerReported {

    public record Rules(List<TechnicalItem> technicalItems, List<String> technicalWords, List<String> decisionWords,
                        List<String> preferenceWords, List<String> staffWords) {}

    public record TechnicalItem(String id, String title) {}

    private static final CustomerReported STANDARD = load(new ObjectMapper());

    private final Rules rules;
    private final Set<String> ids;

    /** The rules shipped with the app. */
    public static CustomerReported standard() {
        return STANDARD;
    }

    CustomerReported(Rules rules) {
        this.rules = rules;
        this.ids = rules.technicalItems().stream().map(TechnicalItem::id).collect(Collectors.toUnmodifiableSet());
    }

    public static CustomerReported load(ObjectMapper mapper) {
        try (InputStream in = CustomerReported.class.getResourceAsStream("/customer-reported.json")) {
            if (in == null) throw new IllegalStateException("customer-reported.json missing");
            return new CustomerReported(mapper.copy()
                    .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                    .readValue(in, Rules.class));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Rules rules() {
        return rules;
    }

    /** A listed item, or, for other templates without fixed ids, a question about something measurable. */
    public boolean technical(String id, String title) {
        return (id != null && ids.contains(id)) || technicalTitle(title);
    }

    boolean technicalTitle(String title) {
        if (title == null) return false;
        String t = title.toLowerCase(Locale.ROOT);
        return rules.technicalWords().stream().anyMatch(t::contains)
                && rules.preferenceWords().stream().noneMatch(t::contains)
                && rules.decisionWords().stream().noneMatch(t::contains);
    }

    /** The speaker works for the installer (consultant, installer, ...), so what they say is not a customer report. */
    public boolean staff(String speakerDescription) {
        if (speakerDescription == null) return false;
        String s = speakerDescription.toLowerCase(Locale.ROOT);
        return rules.staffWords().stream().anyMatch(s::contains);
    }
}
