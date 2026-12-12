package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.entities.*;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.*;
import de.pitpath.sitevisit.repositories.*;
import de.pitpath.sitevisit.services.ChecklistTemplateService;
import de.pitpath.sitevisit.services.VisitChecklistState;
import de.pitpath.sitevisit.services.VisitJson;
import de.pitpath.sitevisit.services.PhotoReferences;
import de.pitpath.sitevisit.storage.ContentStorageService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class PipelineOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(PipelineOrchestrator.class);
    private static final List<RunStatus> ACTIVE = List.of(RunStatus.QUEUED, RunStatus.RUNNING);

    private final ImageAnalysisPipeline image;
    private final TextClaimExtractor text;
    private final ChecklistSynthesizer synthesis;
    private final SpeechTranscriber speech;
    private final DeterministicVerifier verifier;
    private final PipelineTracer tracer;
    private final ChecklistEngine checklistEngine;
    private final ChecklistTemplateService templates;
    private final VisitChecklistState state;
    private final VisitJson json;
    private final PhotoReferences photoReferences;
    private final ContentStorageService storage;
    private final VisitRepository visits;
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final PipelineRunRepository runs;
    private final TransactionTemplate transactions;
    private final PipelineRunEvents events;

    public PipelineOrchestrator(PipelineProperties properties, List<ImageAnalysisPipeline> images,
                                List<TextClaimExtractor> texts, List<ChecklistSynthesizer> synthesizers,
                                List<SpeechTranscriber> transcribers, DeterministicVerifier verifier,
                                PipelineTracer tracer, ChecklistEngine checklistEngine, ChecklistTemplateService templates,
                                VisitChecklistState state, VisitJson json, PhotoReferences photoReferences, ContentStorageService storage,
                                VisitRepository visits, VisitPhotoRepository photos, VisitSourceRepository sources,
                                PipelineRunRepository runs, TransactionTemplate transactions, PipelineRunEvents events) {
        image = select(images, ImageAnalysisPipeline::strategyName, properties.imageStrategy());
        text = select(texts, TextClaimExtractor::strategyName, properties.textStrategy());
        synthesis = select(synthesizers, ChecklistSynthesizer::strategyName, properties.synthesisStrategy());
        speech = select(transcribers, SpeechTranscriber::strategyName, properties.sttStrategy());
        this.verifier = verifier;
        this.tracer = tracer;
        this.checklistEngine = checklistEngine;
        this.templates = templates;
        this.state = state;
        this.json = json;
        this.photoReferences = photoReferences;
        this.storage = storage;
        this.visits = visits;
        this.photos = photos;
        this.sources = sources;
        this.runs = runs;
        this.transactions = transactions;
        this.events = events;
    }

    private static <T> T select(List<T> beans, Function<T, String> name, String configured) {
        Map<String, T> registry = new LinkedHashMap<>();
        for (T bean : beans) {
            String key = name.apply(bean);
            if (registry.putIfAbsent(key, bean) != null) throw new IllegalStateException("Duplicate pipeline strategy " + key);
        }
        T selected = registry.get(configured);
        if (selected == null) throw new IllegalStateException("Unknown pipeline strategy " + configured + ". Available: " + registry.keySet());
        return selected;
    }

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

    public PipelineRunEntity startAsyncRun(UUID visitId, boolean incremental) {
        PipelineRunEntity run = Objects.requireNonNull(transactions.execute(status -> {
            lockVisit(visitId);
            if (runs.existsByVisitIdAndStatusIn(visitId, ACTIVE)) {
                throw new ConflictException("This visit already has a pipeline run in progress");
            }
            return enqueue(visitId, incremental);
        }));
        Thread.startVirtualThread(() -> drain(visitId));
        return run;
    }

    private PipelineRunEntity enqueue(UUID visitId, boolean incremental) {
        var queued = new PipelineRunEntity();
        queued.setVisitId(visitId);
        queued.setStatus(RunStatus.QUEUED);
        queued.setCurrentStage("queued");
        queued.setIncremental(incremental);
        return runs.save(queued);
    }

    // The upload transaction holds the visit lock. Both evidence and the request to
    // process it commit together. Until a worker claims it, one run covers every upload.
    public void queueAfterUpload(VisitEntity visit) {
        UUID id = visit.getId();
        visit.setUpdatedAt(Instant.now());
        if (runs.existsByVisitIdAndStatusIn(id, List.of(RunStatus.QUEUED))) return;
        enqueue(id, true);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                CompletableFuture.delayedExecutor(750, TimeUnit.MILLISECONDS, Thread::startVirtualThread)
                        .execute(() -> drain(id));
            }
        });
    }

    private void drain(UUID visitId) {
        while (true) {
            PipelineRunEntity next = transactions.execute(tx -> {
                if (visits.findForUpdate(visitId).isEmpty()
                        || runs.existsByVisitIdAndStatusIn(visitId, List.of(RunStatus.RUNNING))) return null;
                return runs.findFirstByVisitIdAndStatus(visitId, RunStatus.QUEUED).map(run -> {
                    run.setStatus(RunStatus.RUNNING);
                    run.setStartedAt(Instant.now());
                    return run;
                }).orElse(null);
            });
            if (next == null) return;
            runVisit(next.getId(), visitId, next.isIncremental());
        }
    }

    private static final class Superseded extends RuntimeException {}

    private void checkCurrent(UUID visitId) {
        if (runs.existsByVisitIdAndStatusIn(visitId, List.of(RunStatus.QUEUED))) throw new Superseded();
    }

    public List<PipelineRunEntity> list(UUID visitId) {
        getVisit(visitId);
        return runs.findByVisitIdOrderByCreatedAtDesc(visitId);
    }

    public PipelineRunEntity get(UUID visitId, UUID runId) {
        return runs.findByIdAndVisitId(runId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Pipeline run not found"));
    }

    public SseEmitter subscribe(UUID runId) {
        return events.subscribe(runId, () -> requireRun(runId));
    }

    public String transcribeVoiceNote(UUID visitId, byte[] bytes, String filename, String contentType) {
        TraceContext trace = tracer.startTrace("site-visit-voice-note", visitId.toString(), List.of("visit", "voice-note"),
                Map.of("bytes", bytes.length, "contentType", contentType), Map.of("strategy", speech.strategyName()));
        try {
            String result = speech.transcribe(bytes, filename, contentType, trace);
            tracer.finishTrace(trace, Map.of("characters", result.length()), Map.of());
            return result;
        } catch (RuntimeException e) {
            failTrace(trace, e);
            throw e;
        }
    }

    private PipelineExecutionOutput execute(Checklist checklist, List<PhotoInput> photos, TranscriptDocument transcript,
            List<ExtraDocument> extras, Map<String, FilledItem> locked, Map<String, FilledItem> previous,
            boolean incremental, TraceContext trace, Consumer<PipelineStageEvent> listener,
            Consumer<ImageAnalysisResult> imagesReady) {
        listener.accept(PipelineStageEvent.of("image_analysis", "running", 10, "Inspecting visit photos"));
        ImageAnalysisResult imageResult = image.analyze(new ImageAnalysisContext(checklist, photos, incremental, trace, listener));
        imagesReady.accept(imageResult);
        listener.accept(PipelineStageEvent.of("text_extraction", "running", 48, "Reading transcript and documents"));
        TextExtractionResult textResult = text.extract(checklist, transcript, extras, trace);
        listener.accept(PipelineStageEvent.of("synthesis", "running", 55, "Comparing source claims"));
        SynthesisContext context = new SynthesisContext(checklist, imageResult, textResult, transcript, extras,
                locked, previous, List.copyOf(photos), incremental, trace, listener);
        context = context.withEvidence(synthesis.compareClaims(context));
        listener.accept(PipelineStageEvent.of("synthesis", "running", 57, "Filling checklist answers"));
        FilledChecklist candidate = synthesis.synthesize(context);
        listener.accept(PipelineStageEvent.of("verification", "running", 91, "Checking checklist answers and sources"));
        TraceContext span = tracer.startSpan(trace, "stage-5-deterministic-verification",
                Map.of("candidateItems", candidate.items().size(), "lockedItems", locked.size()), Map.of());
        try {
            DeterministicVerifier.Result verified = verifier.verify(candidate, context, photos, synthesis, span);
            tracer.finishSpan(span, verified.report(), "DEFAULT", null, Map.of());
            return new PipelineExecutionOutput(verified.checklist(), imageResult, textResult, verified.report(),
                    trace.traceId(), candidate, context.evidence());
        } catch (RuntimeException e) {
            tracer.finishSpan(span, null, "ERROR", e.getClass().getSimpleName(), Map.of());
            throw e;
        }
    }

    private void runVisit(UUID runId, UUID visitId, boolean incremental) {
        TraceContext trace = TraceContext.noop();
        try {
            VisitEntity visit = getVisit(visitId);
            Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
            List<VisitPhotoEntity> uploaded = photos.findByVisitIdOrderByFilenameAsc(visitId);
            trace = startTrace(visitId.toString(), List.of("visit"), uploaded.size(), incremental);
            PipelineRunEntity started = requireRun(runId);
            started.setLangfuseTraceId(trace.traceId());
            runs.save(started);
            RunProgress progress = new RunProgress(runId, visitId);
            progress.accept(PipelineStageEvent.of("transcription", "running", 3, "Preparing visit sources"));
            VisitText visitText = loadSources(visitId, trace);
            List<PhotoInput> photoInputs = uploaded.stream().map(photo -> new PhotoInput(photo.getId(), photo.getFilename(),
                    photo.getContentType(), photo.getSha256(), () -> storage.get(photo.getStorageKey()),
                    incremental ? json.reusableObservation(photo.getObservationJson(), image.observationVersion()) : null)).toList();
            Map<String, FilledItem> previous = incremental ? json.filled(visit.getFilledChecklistJson()).items() : Map.of();
            PipelineExecutionOutput output = execute(checklist, photoInputs, visitText.transcript(), visitText.extras(),
                    state.locked(visitId), previous, incremental, trace, progress,
                    result -> saveObservations(photoInputs, result));
            FilledChecklist committed = complete(runId, visitId, checklist, output);
            events.publish(runId, PipelineStageEvent.of("complete", "completed", 100, "Checklist ready"), true);
            finishTrace(trace, checklist, committed, output.verificationReport());
        } catch (RuntimeException e) {
            // Stages may wrap an exception raised by the progress listener.
            if (e instanceof Superseded || runs.existsByVisitIdAndStatusIn(visitId, List.of(RunStatus.QUEUED))) {
                runs.findById(runId).filter(run -> run.getStatus() == RunStatus.RUNNING).ifPresent(run -> {
                    run.setStatus(RunStatus.SUPERSEDED);
                    run.setCompletedAt(Instant.now());
                    runs.save(run);
                    events.publish(runId, PipelineStageEvent.of(run.getCurrentStage(), "superseded",
                            run.getProgressPercent(), "New evidence received"), true);
                });
                tracer.finishTrace(trace, Map.of("status", "superseded"), Map.of());
                return;
            }
            log.error("Pipeline run {} failed: {}", runId, failureReason(e));
            runs.findById(runId).filter(run -> ACTIVE.contains(run.getStatus())).ifPresent(run -> {
                run.setStatus(RunStatus.FAILED);
                run.setErrorMessage(failureReason(e));
                run.setCompletedAt(Instant.now());
                runs.save(run);
                events.publish(runId, PipelineStageEvent.of(run.getCurrentStage(), "failed", run.getProgressPercent(),
                        run.getErrorMessage()), true);
            });
            failTrace(trace, e);
        }
    }

    private VisitText loadSources(UUID visitId, TraceContext trace) {
        TranscriptDocument transcript = null;
        List<ExtraDocument> extras = new ArrayList<>();
        TraceContext span = tracer.startSpan(trace, "stage-1-prepare-sources", Map.of(), Map.of());
        try {
            for (VisitSourceEntity source : sources.findByVisitIdOrderByCreatedAtAsc(visitId)) {
                checkCurrent(visitId);
                if (source.getSourceType() == SourceType.TRANSCRIPT) {
                    transcript = json.read(source.getRawContentJson(), TranscriptDocument.class);
                    continue;
                }
                if (source.getSourceType() == SourceType.AUDIO_VOICE_NOTE && source.getExtractedText() == null) {
                    String transcription = speech.transcribe(storage.get(source.getStorageKey()), source.getFilename().substring(source.getFilename().lastIndexOf('/') + 1), source.getContentType(), span);
                    source.setExtractedText(transcription);
                    photoReferences.resolve(source);
                    sources.save(source);
                }
                String text = source.getExtractedText();
                if (source.getPhotoFilename() != null) {
                    text = "Operator note for photo " + source.getPhotoFilename() + "\n" + text;
                }
                extras.add(new ExtraDocument(source.getFilename(),
                        source.getSourceType() == SourceType.AUDIO_VOICE_NOTE ? "voice_note" : "document", text));
            }
            tracer.finishSpan(span, Map.of("segments", transcript == null ? 0 : transcript.safeSegments().size(),
                    "extraDocuments", extras.size()), "DEFAULT", null, Map.of());
            return new VisitText(transcript, List.copyOf(extras));
        } catch (RuntimeException e) {
            tracer.finishSpan(span, null, "ERROR", e.getClass().getSimpleName(), Map.of());
            throw e;
        }
    }

    // Per-photo observations are independent of later uploads. Keep the work
    // even if new evidence supersedes the visit before synthesis can finish.
    private void saveObservations(List<PhotoInput> photoInputs, ImageAnalysisResult result) {
        transactions.executeWithoutResult(tx -> {
            Instant now = Instant.now();
            Map<String, PhotoObservation> observations = new HashMap<>();
            result.observations().forEach(obs -> observations.put(obs.filename(), obs));
            for (PhotoInput input : photoInputs) {
                if (input.existingObservation() != null) continue;
                PhotoObservation observation = observations.get(input.filename());
                if (observation != null) {
                    VisitPhotoEntity photo = photos.findById(input.photoId()).orElseThrow();
                    photo.setObservationJson(json.writeObservation(observation, image.observationVersion()));
                    photo.setAnalyzedAt(now);
                    photos.save(photo);
                }
            }
        });
    }

    private FilledChecklist complete(UUID runId, UUID visitId, Checklist checklist, PipelineExecutionOutput output) {
        return Objects.requireNonNull(transactions.execute(status -> {
            VisitEntity visit = lockVisit(visitId);
            // Serialize publication with uploads, including one arriving during verification.
            checkCurrent(visitId);
            PipelineRunEntity run = requireRun(runId);
            Instant now = Instant.now();
            // The first pass may be the first time a spoken subject can be matched to a photo.
            for (var source : sources.findByVisitIdOrderByCreatedAtAsc(visitId)) {
                if (source.getSourceType() == SourceType.AUDIO_VOICE_NOTE && source.getPhotoFilename() == null) {
                    photoReferences.resolve(source);
                }
            }
            FilledChecklist filled = state.apply(checklist, output.filledChecklist(), state.locked(visitId));
            String filledJson = json.write(filled);
            run.setImageArtifactsJson(json.write(output.imageResult()));
            run.setTextArtifactsJson(json.write(output.textResult()));
            run.setResultChecklistJson(filledJson);
            run.setVerificationJson(json.write(output.verificationReport()));
            run.setStatus(RunStatus.COMPLETED);
            run.setCurrentStage("complete");
            run.setProgressPercent(100);
            run.setCompletedAt(now);
            runs.save(run);
            visit.setFilledChecklistJson(filledJson);
            visit.setLatestRunId(runId);
            visits.save(visit);
            return filled;
        }));
    }

    private TraceContext startTrace(String sessionId, List<String> tags, int photoCount, boolean incremental) {
        return tracer.startTrace("site-visit-checklist", sessionId, tags,
                Map.of("photoCount", photoCount, "incremental", incremental),
                Map.of("imageStrategy", image.strategyName(), "textStrategy", text.strategyName(),
                        "synthesisStrategy", synthesis.strategyName(), "sttStrategy", speech.strategyName()));
    }

    private void finishTrace(TraceContext trace, Checklist checklist, FilledChecklist output, VerificationReport report) {
        tracer.finishTrace(trace, Map.of("completion", checklistEngine.computeStats(checklist, output),
                "verificationValid", report.valid(), "flagCount", output.flags().size()), Map.of());
    }

    private void failTrace(TraceContext trace, RuntimeException e) {
        tracer.finishTrace(trace, Map.of("error", failureReason(e)), Map.of());
    }

    private static String failureReason(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof OpenAiClient.QuotaExceeded) return "Pipeline failed. " + cause.getMessage();
            if (cause instanceof org.springframework.web.client.RestClientResponseException response) {
                return "Pipeline failed. Upstream service returned HTTP " + response.getStatusCode().value() + ".";
            }
        }
        return "Pipeline failed (" + error.getClass().getSimpleName() + ").";
    }

    private VisitEntity getVisit(UUID id) {
        return visits.findById(id).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
    }

    private VisitEntity lockVisit(UUID id) {
        return visits.findForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
    }

    private PipelineRunEntity requireRun(UUID id) {
        return runs.findById(id).orElseThrow(() -> new ResourceNotFoundException("Pipeline run not found"));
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

    private record VisitText(TranscriptDocument transcript, List<ExtraDocument> extras) {}

    private final class RunProgress implements Consumer<PipelineStageEvent> {
        private final UUID runId;
        private final UUID visitId;
        private final Thread worker = Thread.currentThread();
        private int progress;

        private RunProgress(UUID runId, UUID visitId) {
            this.visitId = visitId;
            this.runId = runId;
        }

        @Override
        public synchronized void accept(PipelineStageEvent event) {
            // Let parallel photo reads finish and cache their results before stopping.
            if (Thread.currentThread() == worker) checkCurrent(visitId);
            if (event.progressPercent() < progress) return;
            progress = event.progressPercent();
            PipelineRunEntity run = requireRun(runId);
            run.setCurrentStage(event.stage());
            run.setProgressPercent(progress);
            runs.save(run);
            events.publish(runId, event, false);
        }
    }
}
