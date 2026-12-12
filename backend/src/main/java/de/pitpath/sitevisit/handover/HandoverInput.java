package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.handover.HandoverModels.FloorPlan;
import de.pitpath.sitevisit.handover.HandoverModels.FundingTotal;
import de.pitpath.sitevisit.handover.HandoverModels.OfferInterest;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.requests.VisitDetails;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Everything the handover is built from, loaded once so assembly stays a pure function.
 * {@code overriddenItems} are fields an operator entered or confirmed; {@code photoNoteFiles} are written notes
 * attached to a photo. Both decide, like in the app, whether a value is still "reported by customer".
 */
public record HandoverInput(
        UUID visitId,
        String title,
        String customerName,
        String address,
        LocalDate visitDate,
        VisitDetails details,
        Checklist checklist,
        FilledChecklist filled,
        List<Photo> photos,
        List<TranscriptSegment> transcript,
        Map<String, String> extractedSpeakerRoles,
        List<String> mentionedHazards,
        List<FloorPlan> floorPlans,
        List<OfferInterest> offers,
        FundingTotal funding,
        Set<String> overriddenItems,
        Set<String> photoNoteFiles,
        Instant now
) {
    /** An uploaded photo. The observation is null until the photo has been analysed. */
    public record Photo(UUID id, String filename, PhotoObservation observation) {}
}
