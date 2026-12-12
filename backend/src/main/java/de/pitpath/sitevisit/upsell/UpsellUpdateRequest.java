package de.pitpath.sitevisit.upsell;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Partial update of one offer. Omitted fields keep their value. {@code interested} takes {@code yes}, {@code no} or
 * {@code unset}.
 */
public record UpsellUpdateRequest(
        @NotBlank @Size(max = 64) String offerId,
        Boolean mentioned,
        @Pattern(regexp = "yes|no|unset") String interested,
        Boolean dismissed
) {}
