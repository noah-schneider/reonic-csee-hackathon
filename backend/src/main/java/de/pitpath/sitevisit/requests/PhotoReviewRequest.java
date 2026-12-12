package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotNull;

/** The operator keeps a photo despite its quality warning, or takes that decision back. */
public record PhotoReviewRequest(@NotNull Boolean qualityAccepted) {
}
