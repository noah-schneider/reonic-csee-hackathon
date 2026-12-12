package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.Set;

/** Only permit the model to select existing entries in a numbered list. */
public final class IndexSelection {
    private IndexSelection() {}

    public static Set<Integer> read(JsonNode response, String field, int size) {
        JsonNode values = response.path(field);
        if (!values.isArray()) throw new IllegalStateException("Missing selection: " + field);
        Set<Integer> selected = new LinkedHashSet<>();
        for (JsonNode value : values) {
            selected.add(index(value, size, field));
        }
        return selected;
    }

    public static int index(JsonNode value, int size, String field) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0 || value.intValue() >= size) {
            throw new IllegalStateException("Invalid selection in " + field);
        }
        return value.intValue();
    }
}
