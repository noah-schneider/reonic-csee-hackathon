package de.pitpath.sitevisit.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.observability.TraceContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class PipelineModels {

    private PipelineModels() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TranscriptDocument(
            String meetingName,
            List<TranscriptSegment> segments
    ) {
        public List<TranscriptSegment> safeSegments() {
            return segments == null ? List.of() : segments;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TranscriptSegment(
            double timeSeconds,
            String speaker,
            String text
    ) {}

    public record ExtraDocument(
            String filename,
            String sourceKind,
            String text
    ) {}

    public record PhotoInput(
            UUID photoId,
            String filename,
            String contentType,
            String sha256,
            Supplier<byte[]> bytesLoader,
            PhotoObservation existingObservation
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PixelStats(
            int width,
            int height,
            double sharpnessScore,
            double meanBrightness,
            String dHashHex,
            boolean likelyBlurry,
            boolean likelyDark,
            String likelyDuplicateOf,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean exactDuplicate
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OcrReading(
            String field,
            String value,
            boolean legible,
            double confidence
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PhotoObservation(
            String filename,
            String sha256,
            boolean usable,
            Boolean usableForReading,
            boolean distractor,
            String duplicateOf,
            List<String> qualityDefects,
            String subjectCategory,
            List<String> candidatePartIds,
            String summary,
            List<String> visualFacts,
            List<OcrReading> ocrReadings,
            List<String> hazards,
            boolean needsDetailOcr,
            double confidence,
            PixelStats pixelStats
    ) {}

    /**
     * Whole-strategy context for ImageAnalysisPipeline SPI so image treatment can be swapped completely.
     */
    public record ImageAnalysisContext(
            Checklist checklist,
            List<PhotoInput> photos,
            boolean incremental,
            TraceContext traceContext,
            Consumer<PipelineStageEvent> progressListener
    ) {}

    public enum ProjectFeature { BUILDING, ROOF_SHAPE, COVERING, OBSTACLE }

    /** Supplemental observations from one photograph. Never an automatic checklist answer. */
    public record ProjectHint(ProjectFeature kind, String value, String clue) {}

    /** Per-photo findings from comparison of the full series. An unlisted criterion is unknown. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SeriesCheck(List<String> issues, List<String> confirmed,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ProjectHint> hints) {
        public SeriesCheck(List<String> issues, List<String> confirmed) {
            this(issues, confirmed, List.of());
        }

        public SeriesCheck {
            hints = hints == null ? List.of() : List.copyOf(hints);
        }
    }

    public record ImageAnalysisResult(
            List<PhotoObservation> observations,
            Map<String, String> strategyMetadata,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, SeriesCheck> seriesChecks
    ) {
        public ImageAnalysisResult(List<PhotoObservation> observations, Map<String, String> strategyMetadata) {
            this(observations, strategyMetadata, Map.of());
        }

        public ImageAnalysisResult {
            seriesChecks = seriesChecks == null ? Map.of() : Map.copyOf(seriesChecks);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TextClaim(
            String topic,
            String claim,
            String speakerRole,
            String sourceType,
            Integer segment,
            String file,
            String quote,
            boolean supersededByLaterStatement,
            boolean usesAmbiguousTerm,
            boolean undecided
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BlockScopeDecision(
            String blockName,
            String scope,
            String reason
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TextExtractionResult(
            List<BlockScopeDecision> blockScopes,
            Map<String, String> speakerRoles,
            List<TextClaim> claims,
            List<String> mentionedHazards,
            Map<String, List<String>> ambiguousTermsDetected
    ) {
        public boolean superseded(Evidence citation) {
            if (claims == null || citation.quote() == null || citation.quote().isBlank()) return false;
            return claims.stream().filter(TextClaim::supersededByLaterStatement)
                    .filter(c -> Objects.equals(c.file(), citation.file()) && Objects.equals(c.segment(), citation.segment()))
                    .anyMatch(c -> c.quote() != null && !c.quote().isBlank()
                            && (citation.quote().contains(c.quote()) || c.quote().contains(citation.quote())));
        }
    }

    /** Persisted visits can receive newer evidence while a model is drafting. */
    public interface VisitProgress extends Consumer<PipelineStageEvent> {
        void checkCurrent();
    }

    public record SynthesisContext(
            Checklist checklist,
            ImageAnalysisResult imageResult,
            TextExtractionResult textResult,
            TranscriptDocument transcript,
            List<ExtraDocument> extraDocuments,
            Map<String, FilledItem> lockedOverrides,
            Map<String, FilledItem> previousItems,
            @JsonIgnore List<PhotoInput> sourcePhotos,
            boolean incremental,
            TraceContext traceContext,
            Consumer<PipelineStageEvent> progressListener,
            VisitEvidence evidence,
            @JsonIgnore SynthesisAudit audit
    ) {
        public SynthesisContext(Checklist checklist, ImageAnalysisResult imageResult, TextExtractionResult textResult,
                                TranscriptDocument transcript, List<ExtraDocument> extraDocuments,
                                Map<String, FilledItem> lockedOverrides, Map<String, FilledItem> previousItems,
                                List<PhotoInput> sourcePhotos, boolean incremental, TraceContext traceContext,
                                Consumer<PipelineStageEvent> progressListener) {
            this(checklist, imageResult, textResult, transcript, extraDocuments, lockedOverrides, previousItems,
                    sourcePhotos, incremental, traceContext, progressListener, null, new SynthesisAudit());
        }

        public SynthesisContext withEvidence(VisitEvidence facts) {
            return new SynthesisContext(checklist, imageResult, textResult, transcript, extraDocuments, lockedOverrides,
                    previousItems, sourcePhotos, incremental, traceContext, progressListener, facts, audit);
        }

        public void checkCurrent() {
            if (progressListener instanceof VisitProgress live) live.checkCurrent();
        }

        public boolean superseded(Evidence citation) {
            return textResult.superseded(citation) || (evidence != null && evidence.corrected(citation));
        }
    }

    public record VerificationReport(
            boolean valid,
            int quotesVerified,
            int quotesRepaired,
            int quotesDropped,
            int itemsRepaired,
            int itemsDowngraded,
            List<String> notes,
            List<ValidationIssue> remainingIssues
    ) {}

    public record PipelineExecutionOutput(
            FilledChecklist filledChecklist,
            ImageAnalysisResult imageResult,
            TextExtractionResult textResult,
            VerificationReport verificationReport,
            String langfuseTraceId,
            FilledChecklist draft,
            VisitEvidence evidence
    ) {
        public PipelineExecutionOutput(FilledChecklist filled, ImageAnalysisResult images, TextExtractionResult text,
                                       VerificationReport verification, String traceId, FilledChecklist draft) {
            this(filled, images, text, verification, traceId, draft, null);
        }
    }

    public record PipelineStageEvent(
            String stage,
            String status,
            int progressPercent,
            String message,
            Instant timestamp
    ) {
        public static PipelineStageEvent of(String stage, String status, int pct, String message) {
            return new PipelineStageEvent(stage, status, pct, message, Instant.now());
        }
    }

    public record FollowUpDraft(
            String recipient,
            String subject,
            String message,
            List<String> missingItems
    ) {}
}
