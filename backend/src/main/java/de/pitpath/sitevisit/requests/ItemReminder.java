package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A next step for the installer, independent of the model answer and its lock. */
public record ItemReminder(@NotNull String reason, @Size(max = 512) String photo) {
    public static final String CHECK_PHOTO = "CHECK_PHOTO";

    public boolean checksPhoto() {
        return CHECK_PHOTO.equals(reason) && photo != null && !photo.isBlank();
    }
}
