package de.pitpath.sitevisit.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

public record VisitRequest(
        @NotBlank @Size(max = 255) String title,
        UUID checklistTemplateId,
        LocalDate visitDate,
        @Size(max = 255) String customerName,
        @Size(max = 512) String address,
        String notes,
        @Valid VisitDetails details
) {}
