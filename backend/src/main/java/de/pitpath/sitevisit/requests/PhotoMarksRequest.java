package de.pitpath.sitevisit.requests;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

/** All coordinates are fractions of the original photo. A lasso is implicitly
 * closed between its last and first point. Old rectangles have no points. */
public record PhotoMarksRequest(@NotNull @PositiveOrZero Long expectedVersion,
                                @NotNull @Size(max = 100) List<@NotNull @Valid Mark> marks) {
    public record Vertex(@NotNull Double x, @NotNull Double y) {
        boolean inside() {
            return x != null && y != null && x >= 0 && y >= 0 && x <= 1 && y <= 1;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Mark(@NotNull Double x, @NotNull Double y, @NotNull Double width, @NotNull Double height,
                       @NotBlank @Size(max = 500) String comment,
                       @Size(min = 3, max = 256) List<@NotNull @Valid Vertex> points,
                       @Pattern(regexp = "#[0-9a-fA-F]{6}") String color) {
        private static final double EPSILON = 1e-7;

        public boolean withinPhoto() {
            if (!(x >= 0 && y >= 0 && width > 0 && height > 0
                    && x + width <= 1.0 && y + height <= 1.0)) return false;
            if (points == null) return true;
            if (points.size() < 3 || points.size() > 256 || !points.stream().allMatch(Vertex::inside)) return false;

            // Keep the legacy bounds accurate without accepting an unrelated
            // bounding box or a zero-area line as an annotation.
            double left = 1, top = 1, right = 0, bottom = 0, twiceArea = 0;
            Vertex previous = points.getLast();
            for (Vertex point : points) {
                left = Math.min(left, point.x());
                right = Math.max(right, point.x());
                top = Math.min(top, point.y());
                bottom = Math.max(bottom, point.y());
                twiceArea += previous.x() * point.y() - point.x() * previous.y();
                previous = point;
            }
            return Math.abs(twiceArea) > 1e-6
                    && Math.abs(left - x) <= EPSILON && Math.abs(top - y) <= EPSILON
                    && Math.abs(right - (x + width)) <= EPSILON && Math.abs(bottom - (y + height)) <= EPSILON;
        }
    }
}
