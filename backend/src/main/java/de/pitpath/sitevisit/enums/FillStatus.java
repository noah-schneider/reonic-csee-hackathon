package de.pitpath.sitevisit.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum FillStatus {
    FILLED("filled"),
    MISSING("missing"),
    CONFLICT("conflict"),
    NEEDS_HUMAN("needs_human"),
    NOT_APPLICABLE("not_applicable");

    private final String wire;

    FillStatus(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    @JsonCreator
    public static FillStatus fromWire(String raw) {
        if (raw == null) {
            return null;
        }
        for (FillStatus status : values()) {
            if (status.wire.equalsIgnoreCase(raw) || status.name().equalsIgnoreCase(raw)) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown FillStatus: " + raw);
    }
}
