package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.SynthesisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface ChecklistSynthesizer {

    String strategyName();

    default VisitEvidence compareClaims(SynthesisContext context) {
        return VisitEvidence.collect(context);
    }

    FilledChecklist synthesize(SynthesisContext context);

    /** Propose disputes separately so verification can distinguish an original answer from a replacement. */
    default Optional<FilledChecklist> reviewConflicts(FilledChecklist draft, SynthesisContext context, TraceContext trace) {
        return Optional.empty();
    }

    /** A visual review may replace photo slots and quality checks before normal validation. */
    default Map<String, FilledItem> reviewPhotos(FilledChecklist proposed, SynthesisContext context,
                                                List<PhotoInput> photos, TraceContext trace) {
        return Map.of();
    }

    /** A reviewer may retain existing answers and flags, never introduce new content. */
    record EvidenceReview(Set<String> supportedItems, Set<Integer> retainedFlags, Set<String> confirmedConflicts,
                          Map<String, Set<String>> supportedOptions, Set<String> supportedOriginals,
                          Set<String> absentEvidence) {
        public EvidenceReview(Set<String> supportedItems, Set<Integer> retainedFlags, Set<String> confirmedConflicts,
                              Map<String, Set<String>> supportedOptions, Set<String> supportedOriginals) {
            this(supportedItems, retainedFlags, confirmedConflicts, supportedOptions, supportedOriginals, Set.of());
        }

        public EvidenceReview(Set<String> supportedItems, Set<Integer> retainedFlags, Set<String> confirmedConflicts) {
            this(supportedItems, retainedFlags, confirmedConflicts, Map.of(), Set.of());
        }
    }

    default Optional<EvidenceReview> review(FilledChecklist candidate, Map<String, FilledItem> originals,
                                            SynthesisContext context, TraceContext trace) {
        return Optional.empty();
    }

    FilledItem repairItem(
            ChecklistItem item,
            FilledItem invalidItem,
            List<String> validationErrors,
            SynthesisContext context,
            TraceContext traceContext
    );
}
