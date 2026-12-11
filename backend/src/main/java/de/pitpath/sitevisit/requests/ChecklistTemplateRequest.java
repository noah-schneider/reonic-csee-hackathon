package de.pitpath.sitevisit.requests;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ChecklistTemplateRequest(@Size(max = 255) String name, @NotNull Checklist checklist) {}
