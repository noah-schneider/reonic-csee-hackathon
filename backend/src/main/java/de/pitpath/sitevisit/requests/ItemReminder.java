package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A next step for the installer, independent of the model answer and its lock. */
public record ItemReminder(@NotNull Reason reason, @Size(max = 512) String photo) {
    public enum Reason { ASK_CUSTOMER, NO_ACCESS, CHECK_PHOTO }
}
