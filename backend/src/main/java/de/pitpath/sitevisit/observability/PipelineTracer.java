package de.pitpath.sitevisit.observability;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public interface PipelineTracer {

    boolean isEnabled();

    TraceContext startTrace(
            String name,
            String sessionId,
            List<String> tags,
            Object input,
            Map<String, Object> metadata
    );

    default void finishVisit(TraceContext ctx, Checklist template, FilledChecklist filled, Map<String, Object> summary) {
        finishTrace(ctx, summary, Map.of());
    }

    void finishTrace(TraceContext ctx, Object output, Map<String, Object> metadata);

    TraceContext startSpan(
            TraceContext parent,
            String name,
            Object input,
            Map<String, Object> metadata
    );

    void finishSpan(
            TraceContext spanCtx,
            Object output,
            String level,
            String statusMessage,
            Map<String, Object> metadata
    );

    void recordGeneration(
            TraceContext parent,
            String name,
            String model,
            Map<String, Object> modelParameters,
            Object input,
            Object output,
            TokenUsage usage,
            Instant startTime,
            Instant endTime,
            String level,
            String statusMessage,
            Map<String, Object> metadata
    );

    void recordScore(
            String traceId,
            String observationId,
            String name,
            double value,
            String comment
    );

    void flush();

    record TokenUsage(Integer inputTokens, Integer outputTokens, Integer totalTokens, int cachedInputTokens) {
        public static TokenUsage empty() {
            return new TokenUsage(null, null, null, 0);
        }
    }
}
