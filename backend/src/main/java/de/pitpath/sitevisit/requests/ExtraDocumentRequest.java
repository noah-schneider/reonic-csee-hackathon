package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ExtraDocumentRequest(@NotBlank @Size(max = 240) String filename, @NotBlank String text) {}
