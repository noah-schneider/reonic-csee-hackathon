package de.pitpath.sitevisit.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

/** Rectangles in normalized original-image coordinates, independent of screen, crop and zoom. */
public record PhotoMarksRequest(@NotNull @PositiveOrZero Long expectedVersion,
                                @NotNull @Size(max = 100) List<@NotNull @Valid Mark> marks) {
    public record Mark(@NotNull Double x, @NotNull Double y, @NotNull Double width, @NotNull Double height,
                       @NotBlank @Size(max = 500) String comment) {
        public boolean withinPhoto() {
            return x >= 0 && y >= 0 && width > 0 && height > 0
                    && x + width <= 1.0 && y + height <= 1.0;
        }
    }
}
