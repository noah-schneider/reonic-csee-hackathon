package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** A null value confirms the proposal as written. Editing requires explicit text. */
public record PhotoDetailRequest(@NotNull UUID expectedVersion, @NotNull Action action,
                                 @Size(max = 160) String value) {
    public enum Action { CONFIRM, DISMISS }
}
