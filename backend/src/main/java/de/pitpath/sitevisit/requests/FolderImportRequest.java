package de.pitpath.sitevisit.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record FolderImportRequest(@NotBlank @Size(max = 1024) String folder, @Valid VisitRequest visit) {}
