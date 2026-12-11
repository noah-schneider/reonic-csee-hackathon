package de.pitpath.sitevisit.observability;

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

    record TokenUsage(Integer inputTokens, Integer outputTokens, Integer totalTokens) {
        public static TokenUsage empty() {
            return new TokenUsage(null, null, null);
        }
    }
}
