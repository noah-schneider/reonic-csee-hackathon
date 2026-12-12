package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ExtraDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineExecutionOutput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineStageEvent;
import de.pitpath.sitevisit.pipeline.PipelineModels.SynthesisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.TextExtractionResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.VerificationReport;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Run the selected stages for both persisted visits and in-memory evaluations. */
@Service
@RequiredArgsConstructor
public class PipelineExecution {
    private final PipelineStrategies strategies;
    private final DeterministicVerifier verifier;
    private final PipelineTracer tracer;
    private final ChecklistEngine checklistEngine;

    public PipelineExecutionOutput executeInMemory(Checklist checklist, List<PhotoInput> photos,
            TranscriptDocument transcript, List<ExtraDocument> extras, Map<String, FilledItem> lockedOverrides,
            String sessionId, List<String> tags, Consumer<PipelineStageEvent> listener) {
        TraceContext trace = startTrace(sessionId, tags, photos.size(), false);
        try {
            PipelineExecutionOutput output = execute(checklist, photos, transcript, extras, lockedOverrides,
                    Map.of(), false, trace, listener == null ? ignored -> {} : listener, ignored -> {});
            finishTrace(trace, checklist, output.filledChecklist(), output.verificationReport());
            return output;
        } catch (RuntimeException e) {
            failTrace(trace, e);
            throw new ExecutionFailed(trace.traceId(), failureReason(e), e);
        }
    }

    public String transcribeVoiceNote(UUID visitId, byte[] bytes, String filename, String contentType) {
        TraceContext trace = tracer.startTrace("site-visit-voice-note", visitId.toString(), List.of("visit", "voice-note"),
                Map.of("bytes", bytes.length, "contentType", contentType), Map.of("strategy", strategies.speech.strategyName()));
        try {
            String result = strategies.speech.transcribe(bytes, filename, contentType, trace);
            tracer.finishTrace(trace, Map.of("characters", result.length()), Map.of());
            return result;
        } catch (RuntimeException e) {
            failTrace(trace, e);
            throw e;
        }
    }

    PipelineExecutionOutput execute(Checklist checklist, List<PhotoInput> photos, TranscriptDocument transcript,
            List<ExtraDocument> extras, Map<String, FilledItem> locked, Map<String, FilledItem> previous,
            boolean incremental, TraceContext trace, Consumer<PipelineStageEvent> listener,
            Consumer<ImageAnalysisResult> imagesReady) {
        listener.accept(PipelineStageEvent.of("image_analysis", "running", 10, "Inspecting visit photos"));
        ImageAnalysisResult imageResult;
        TextExtractionResult textResult;
        // Only the coordinator emits stage transitions. Persist completed photo work even
        // when a newer upload supersedes this run or the independent text read fails.
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var reading = workers.submit(() -> strategies.text.extract(checklist, transcript, extras, trace));
            try {
                imageResult = strategies.image.analyze(new ImageAnalysisContext(checklist, photos, incremental, trace, listener));
                imagesReady.accept(imageResult);
                listener.accept(PipelineStageEvent.of("text_extraction", "running", 48, "Checking transcript and documents"));
                textResult = reading.get();
            } finally {
                // Interrupt the worker itself so close() waits for its cleanup before the trace ends.
                if (!reading.isDone()) workers.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during text extraction", interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException("Text extraction failed", failed.getCause());
        }
        listener.accept(PipelineStageEvent.of("synthesis", "running", 55, "Comparing source claims"));
        SynthesisContext context = new SynthesisContext(checklist, imageResult, textResult, transcript, extras,
                locked, previous, List.copyOf(photos), incremental, trace, listener);
        context = context.withEvidence(strategies.synthesis.compareClaims(context));
        listener.accept(PipelineStageEvent.of("synthesis", "running", 57, "Filling checklist answers"));
        FilledChecklist candidate = strategies.synthesis.synthesize(context);
        listener.accept(PipelineStageEvent.of("verification", "running", 91, "Checking checklist answers and sources"));
        TraceContext span = tracer.startSpan(trace, "stage-5-deterministic-verification",
                Map.of("candidateItems", candidate.items().size(), "lockedItems", locked.size()), Map.of());
        try {
            DeterministicVerifier.Result verified = verifier.verify(candidate, context, photos, strategies.synthesis, span);
            // The verification notes may quote customer statements or name uploaded files.
            var report = verified.report();
            tracer.finishSpan(span, Map.of("valid", report.valid(), "quotesVerified", report.quotesVerified(),
                    "quotesRepaired", report.quotesRepaired(), "quotesDropped", report.quotesDropped(),
                    "itemsRepaired", report.itemsRepaired(), "itemsDowngraded", report.itemsDowngraded(),
                    "remainingIssueCount", report.remainingIssues().size()), "DEFAULT", null, Map.of());
            return new PipelineExecutionOutput(verified.checklist(), context.audit().reviewed(imageResult),
                    textResult, verified.report(),
                    trace.traceId(), candidate, context.evidence());
        } catch (RuntimeException e) {
            tracer.finishSpan(span, null, e instanceof CancellationException ? "WARNING" : "ERROR",
                    e.getClass().getSimpleName(), Map.of());
            throw e;
        }
    }

    TraceContext startTrace(String sessionId, List<String> tags, int photoCount, boolean incremental) {
        return tracer.startTrace("site-visit-checklist", sessionId, tags,
                Map.of("photoCount", photoCount, "incremental", incremental),
                Map.of("imageStrategy", strategies.image.strategyName(), "textStrategy", strategies.text.strategyName(),
                        "synthesisStrategy", strategies.synthesis.strategyName(), "sttStrategy", strategies.speech.strategyName()));
    }

    void finishTrace(TraceContext trace, Checklist checklist, FilledChecklist output, VerificationReport report) {
        tracer.finishVisit(trace, checklist, output, Map.of("completion", checklistEngine.computeStats(checklist, output),
                "verificationValid", report.valid(), "flagCount", output.flags().size()));
    }

    void failTrace(TraceContext trace, RuntimeException e) {
        tracer.finishTrace(trace, Map.of("error", failureReason(e)), Map.of());
    }

    static String failureReason(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof OpenAiClient.QuotaExceeded) return "Pipeline failed. " + cause.getMessage();
            if (cause instanceof org.springframework.web.client.RestClientResponseException response) {
                return "Pipeline failed. Upstream service returned HTTP " + response.getStatusCode().value() + ".";
            }
        }
        return "Pipeline failed (" + error.getClass().getSimpleName() + ").";
    }

    public static final class ExecutionFailed extends IllegalStateException {
        private final String traceId;

        private ExecutionFailed(String traceId, String message, Throwable cause) {
            super(message, cause);
            this.traceId = traceId;
        }

        public String traceId() {
            return traceId;
        }
    }
}
