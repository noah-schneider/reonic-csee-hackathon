package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineExecutionOutput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineStageEvent;
import de.pitpath.sitevisit.repositories.PipelineRunRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.services.ChecklistTemplateService;
import de.pitpath.sitevisit.services.VisitChecklistState;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Queue and serialize visit runs, publish progress, and guard against superseded results. */
@Service
@RequiredArgsConstructor
public class PipelineOrchestrator {
    private final PipelineExecution execution;
    private final VisitPipelineData data;
    private final VisitRepository visits;
    private final PipelineRunRepository runs;
    private final TransactionTemplate transactions;
    private final PipelineRunEvents events;
    private final ChecklistTemplateService templates;
    private final VisitChecklistState state;
    private final PipelineTracer tracer;

    private static final Logger log = LoggerFactory.getLogger(PipelineOrchestrator.class);
    private static final List<RunStatus> ACTIVE = List.of(RunStatus.QUEUED, RunStatus.RUNNING);

    public PipelineRunEntity startAsyncRun(UUID visitId, boolean incremental) {
        PipelineRunEntity run = Objects.requireNonNull(transactions.execute(status -> {
            visits.lock(visitId);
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

    private static final class Superseded extends java.util.concurrent.CancellationException {}

    private void checkCurrent(UUID visitId) {
        if (runs.existsByVisitIdAndStatusIn(visitId, List.of(RunStatus.QUEUED))) throw new Superseded();
    }

    public List<PipelineRunEntity> list(UUID visitId) {
        visits.require(visitId);
        return runs.findByVisitIdOrderByCreatedAtDesc(visitId);
    }

    public PipelineRunEntity get(UUID visitId, UUID runId) {
        return runs.findByIdAndVisitId(runId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Pipeline run not found"));
    }

    public SseEmitter subscribe(UUID runId) {
        return events.subscribe(runId, () -> requireRun(runId));
    }

    private void runVisit(UUID runId, UUID visitId, boolean incremental) {
        TraceContext trace = TraceContext.noop();
        try {
            VisitEntity visit = visits.require(visitId);
            Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
            var photoInputs = data.photoInputs(visitId, incremental);
            trace = execution.startTrace(visitId.toString(), List.of("visit"), photoInputs.size(), incremental);
            PipelineRunEntity started = requireRun(runId);
            started.setLangfuseTraceId(trace.traceId());
            runs.save(started);
            RunProgress progress = new RunProgress(runId, visitId);
            progress.accept(PipelineStageEvent.of("transcription", "running", 3, "Preparing visit sources"));
            var visitText = data.loadSources(visitId, trace, () -> checkCurrent(visitId));
            PipelineExecutionOutput output = execution.execute(checklist, photoInputs, visitText.transcript(),
                    visitText.extras(), state.locked(visitId), data.previous(visit, incremental), incremental,
                    trace, progress, result -> data.saveObservations(photoInputs, result));
            FilledChecklist committed = complete(runId, visitId, checklist, output);
            events.publish(runId, PipelineStageEvent.of("complete", "completed", 100, "Checklist ready"), true);
            execution.finishTrace(trace, checklist, committed, output.verificationReport());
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
            log.error("Pipeline run {} failed: {}", runId, PipelineExecution.failureReason(e));
            runs.findById(runId).filter(run -> ACTIVE.contains(run.getStatus())).ifPresent(run -> {
                run.setStatus(RunStatus.FAILED);
                run.setErrorMessage(PipelineExecution.failureReason(e));
                run.setCompletedAt(Instant.now());
                runs.save(run);
                events.publish(runId, PipelineStageEvent.of(run.getCurrentStage(), "failed", run.getProgressPercent(),
                        run.getErrorMessage()), true);
            });
            execution.failTrace(trace, e);
        }
    }

    private FilledChecklist complete(UUID runId, UUID visitId, Checklist checklist, PipelineExecutionOutput output) {
        return Objects.requireNonNull(transactions.execute(status -> {
            VisitEntity visit = visits.lock(visitId);
            // Serialize publication with uploads, including one arriving during verification.
            checkCurrent(visitId);
            PipelineRunEntity run = requireRun(runId);
            return data.publish(visit, run, checklist, output);
        }));
    }

    private PipelineRunEntity requireRun(UUID id) {
        return runs.findById(id).orElseThrow(() -> new ResourceNotFoundException("Pipeline run not found"));
    }

    private final class RunProgress implements PipelineModels.VisitProgress {
        private final UUID runId;
        private final UUID visitId;
        private final Thread worker = Thread.currentThread();
        private int progress;

        private RunProgress(UUID runId, UUID visitId) {
            this.visitId = visitId;
            this.runId = runId;
        }

        @Override
        public void checkCurrent() {
            PipelineOrchestrator.this.checkCurrent(visitId);
        }

        @Override
        public synchronized void accept(PipelineStageEvent event) {
            // Let parallel photo reads finish and cache their results before stopping.
            if (Thread.currentThread() == worker) checkCurrent();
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
