package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineStageEvent;
import java.io.IOException;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
class PipelineRunEvents {

    private final Map<UUID, Set<SseEmitter>> subscribers = new HashMap<>();

    synchronized SseEmitter subscribe(UUID id, Supplier<PipelineRunEntity> currentRun) {
        PipelineRunEntity run = currentRun.get();
        SseEmitter emitter = new SseEmitter(15 * 60 * 1000L);
        emitter.onCompletion(() -> remove(id, emitter));
        emitter.onTimeout(() -> remove(id, emitter));
        emitter.onError(error -> remove(id, emitter));
        String status = run.getStatus().name().toLowerCase(Locale.ROOT);
        boolean terminal = run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.FAILED;
        PipelineStageEvent current = PipelineStageEvent.of(run.getCurrentStage(), status, run.getProgressPercent(),
                run.getErrorMessage() == null ? "Pipeline " + status : run.getErrorMessage());
        if (!terminal) subscribers.computeIfAbsent(id, ignored -> new HashSet<>()).add(emitter);
        send(id, emitter, current, terminal);
        return emitter;
    }

    synchronized void publish(UUID id, PipelineStageEvent event, boolean terminal) {
        Set<SseEmitter> targets = terminal ? subscribers.remove(id) : subscribers.get(id);
        if (targets != null) List.copyOf(targets).forEach(emitter -> send(id, emitter, event, terminal));
    }

    private void send(UUID id, SseEmitter emitter, PipelineStageEvent event, boolean terminal) {
        try {
            emitter.send(SseEmitter.event().name("stage").data(event));
            if (terminal) emitter.complete();
        } catch (IOException | IllegalStateException e) {
            remove(id, emitter);
        }
    }

    private synchronized void remove(UUID id, SseEmitter emitter) {
        Set<SseEmitter> targets = subscribers.get(id);
        if (targets != null && targets.remove(emitter) && targets.isEmpty()) subscribers.remove(id);
    }
}
