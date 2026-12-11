package de.pitpath.sitevisit.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum FlagLevel {
    HIGH("high"),
    MEDIUM("medium"),
    LOW("low");

    private final String wire;

    FlagLevel(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    @JsonCreator
    public static FlagLevel fromWire(String raw) {
        if (raw == null) {
            return MEDIUM;
        }
        for (FlagLevel level : values()) {
            if (level.wire.equalsIgnoreCase(raw) || level.name().equalsIgnoreCase(raw)) {
                return level;
            }
        }
        return MEDIUM;
    }
}
