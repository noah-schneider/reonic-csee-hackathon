package de.pitpath.sitevisit.observability;

public record TraceContext(
        String traceId,
        String parentObservationId
) {
    public static TraceContext noop() {
        return new TraceContext(null, null);
    }

    public boolean isActive() {
        return traceId != null && !traceId.isBlank();
    }

    public TraceContext withParent(String spanId) {
        return new TraceContext(traceId, spanId);
    }
}
