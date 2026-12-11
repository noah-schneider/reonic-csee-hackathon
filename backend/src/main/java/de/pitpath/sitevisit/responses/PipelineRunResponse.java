package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.VerificationReport;
import java.time.Instant;
import java.util.UUID;

public record PipelineRunResponse(UUID id, UUID visitId, RunStatus status, boolean incremental, String currentStage,
                                  int progressPercent, String langfuseTraceId, String errorMessage,
                                  Instant startedAt, Instant completedAt, VerificationReport verification) {
    public static PipelineRunResponse from(PipelineRunEntity entity, VerificationReport verification) {
        return new PipelineRunResponse(entity.getId(), entity.getVisitId(), entity.getStatus(), entity.isIncremental(),
                entity.getCurrentStage(), entity.getProgressPercent(), entity.getLangfuseTraceId(), entity.getErrorMessage(),
                entity.getStartedAt(), entity.getCompletedAt(), verification);
    }
}
