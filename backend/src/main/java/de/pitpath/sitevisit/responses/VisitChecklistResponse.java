package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record VisitChecklistResponse(
        ChecklistTemplateResponse.Summary template,
        Checklist checklist,
        Map<String, FilledItem> items,
        Map<String, LockedOverride> lockedOverrides,
        Set<String> hiddenItemIds,
        List<VisitPhotoResponse> photos,
        List<ChecklistFlag> flags,
        CompletionStats completion
) {
    public record LockedOverride(boolean locked, Instant updatedAt, FilledItem original) {}
}
