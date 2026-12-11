package de.pitpath.sitevisit.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.observability.TraceContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
            String likelyDuplicateOf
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

    public record ImageAnalysisResult(
            List<PhotoObservation> observations,
            Map<String, String> strategyMetadata
    ) {}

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
    ) {}

    public record SynthesisContext(
            Checklist checklist,
            ImageAnalysisResult imageResult,
            TextExtractionResult textResult,
            TranscriptDocument transcript,
            List<ExtraDocument> extraDocuments,
            Map<String, FilledItem> lockedOverrides,
            Map<String, FilledItem> previousItems,
            boolean incremental,
            TraceContext traceContext,
            Consumer<PipelineStageEvent> progressListener
    ) {}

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
            String langfuseTraceId
    ) {}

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
