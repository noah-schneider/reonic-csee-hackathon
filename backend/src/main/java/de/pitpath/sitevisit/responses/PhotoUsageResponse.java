package de.pitpath.sitevisit.responses;

import java.util.List;

public record PhotoUsageResponse(String version, List<Usage> references, boolean identicalOnly, String blocked) {
    public record Usage(String kind, String label) {}
}
