package de.pitpath.sitevisit.checklist;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistBlock;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;

/** Exact template headings and appointment codes, shared with the operator app.
 * Spoken terms are ambiguous and belong to the terminology service. */
public enum Trade {
    PV, HEAT_PUMP;

    private static final Map<String, Trade> HEADINGS = headings();

    private static Map<String, Trade> headings() {
        try (var stream = Trade.class.getResourceAsStream("/checklist-trades.json")) {
            return new ObjectMapper().readValue(stream, new TypeReference<>() {});
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static Trade from(String heading) {
        return heading == null ? null : HEADINGS.get(heading.strip().toLowerCase(Locale.ROOT));
    }

    public static Trade of(ChecklistBlock block) {
        Trade trade = from(block.name());
        if (trade != null) return trade;
        // Registration headings repeat. Only a single trade segment can disambiguate them.
        if (block.segments() == null || block.segments().size() != 1) return null;
        return from(block.segments().getFirst().name());
    }
}
