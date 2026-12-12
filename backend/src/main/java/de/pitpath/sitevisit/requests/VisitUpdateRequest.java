package de.pitpath.sitevisit.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record VisitUpdateRequest(
        @NotBlank @Size(max = 255) String title,
        LocalDate visitDate,
        @Size(max = 255) String customerName,
        @Size(max = 512) String address,
        String notes,
        @Valid VisitDetails details
) {}
