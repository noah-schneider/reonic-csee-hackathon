package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.checklist.PhotoDetail;
import de.pitpath.sitevisit.services.WhatsAppQuestions.Question;
import de.pitpath.sitevisit.services.WhatsAppQuestions.SiteCheck;
import de.pitpath.sitevisit.requests.ItemReminder;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record VisitChecklistResponse(
        ChecklistTemplateResponse.Summary template,
        Checklist checklist,
        Map<String, FilledItem> items,
        Map<String, LockedOverride> lockedOverrides,
        Map<String, ItemReminder> fieldReminders,
        Set<String> hiddenItemIds,
        List<VisitPhotoResponse> photos,
        List<PhotoDetail> photoDetails,
        Map<String, String> retiredPhotoLinks,
        List<ChecklistFlag> flags,
        CompletionStats completion,
        boolean cachedAnalysisOnly,
        List<Question> followUpQuestions,
        List<SiteCheck> followUpSiteChecks
) {
    public record LockedOverride(boolean locked, Instant updatedAt, FilledItem original) {}
}
