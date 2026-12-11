package de.pitpath.sitevisit.requests;

import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.enums.FillStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ItemOverrideRequest(
        Object value,
        @NotNull FillStatus status,
        @Size(max = 40) List<@NotNull Evidence> evidence,
        @Size(max = 5000) String note
) {
    public FilledItem toItem() {
        return new FilledItem(value, status, null, evidence == null ? null : List.copyOf(evidence), note);
    }
}
