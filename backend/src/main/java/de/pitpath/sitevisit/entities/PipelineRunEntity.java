package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "pipeline_runs")
public class PipelineRunEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private RunStatus status;

    @Column(name = "incremental", nullable = false)
    private boolean incremental;

    @Column(name = "current_stage", length = 64)
    private String currentStage;

    @Column(name = "progress_percent", nullable = false)
    private int progressPercent;

    @Column(name = "langfuse_trace_id", length = 128)
    private String langfuseTraceId;

    @Column(name = "image_artifacts_json", columnDefinition = "TEXT")
    private String imageArtifactsJson;

    @Column(name = "text_artifacts_json", columnDefinition = "TEXT")
    private String textArtifactsJson;

    @Column(name = "result_checklist_json", columnDefinition = "TEXT")
    private String resultChecklistJson;

    @Column(name = "verification_json", columnDefinition = "TEXT")
    private String verificationJson;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;
}
