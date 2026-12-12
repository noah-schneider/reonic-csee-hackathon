package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;

/** Display and scheduling metadata only. Never used as pipeline evidence. */
public record VisitDetails(
        @Pattern(regexp = "pv|hp|both") String scope,
        @Pattern(regexp = "([01][0-9]|2[0-3]):[0-5][0-9]") String start,
        @Pattern(regexp = "([01][0-9]|2[0-3]):[0-5][0-9]") String end,
        @Size(max = 100) Map<@Size(max = 255) String, @Size(max = 512) String> speakers
) {}
