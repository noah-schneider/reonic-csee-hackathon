package de.pitpath.sitevisit.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.config.LangfuseProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Exports completed spans through Langfuse's OTLP/HTTP JSON endpoint. */
@Service
public class LangfuseClient implements PipelineTracer {

    private static final Logger log = LoggerFactory.getLogger(LangfuseClient.class);
    private static final int EXPORT_BATCH_SIZE = 30;
    private static final String OBS = "langfuse.observation.";
    private static final String PROJECT_HEADER = "langfuse-project-id";

    private final LangfuseProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final Map<String, ActiveTrace> traces = new ConcurrentHashMap<>();
    private final Map<String, PendingSpan> spans = new ConcurrentHashMap<>();
    private final Queue<Map<String, Object>> scores = new ConcurrentLinkedQueue<>();
    private final VisitExperiment experiment;
    private String projectId;

    public LangfuseClient(LangfuseProperties properties, ObjectMapper objectMapper,
                          @Value("${LANGFUSE_EXPERIMENT_FILE:}") String experimentFile) throws IOException {
        experiment = experimentFile.isBlank() ? null
                : objectMapper.readValue(Path.of(experimentFile).toFile(), VisitExperiment.class);
        if (experiment != null && !properties.isActive()) {
            throw new IllegalStateException("Experiments require Langfuse credentials");
        }
        this.properties = properties;
        this.objectMapper = objectMapper;
        if (properties.isActive()) {
            HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(Duration.ofSeconds(30));
            restClient = RestClient.builder().baseUrl(properties.baseUrl()).requestFactory(factory).build();
        } else {
            restClient = null;
        }
    }

    @Override
    public boolean isEnabled() {
        return restClient != null;
    }

    @Override
    public TraceContext startTrace(String name, String sessionId, List<String> tags, Object input, Map<String, Object> metadata) {
        if (!isEnabled()) return TraceContext.noop();
        String id = uuid();
        String rootId = spanId();
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("langfuse.trace.name", name);
        attributes.put("langfuse.environment", properties.environment());
        attributes.put("langfuse.release", properties.release());
        if (sessionId != null && !sessionId.isBlank()) attributes.put("langfuse.session.id", sessionId);
        if (tags != null && !tags.isEmpty()) attributes.put("langfuse.trace.tags", List.copyOf(tags));
        if (experiment != null && "site-visit-checklist".equals(name) && tags != null && tags.contains("eval")) {
            var item = experiment.attach(sessionId, tags, rootId, attributes);
            input = Map.of("fixtureRef", tags.getLast(), "sha256", item.sha256());
            attributes.put("langfuse.experiment.item.metadata.split", item.split());
        } else if (experiment != null) {
            input = null;
            if ("checklist-grading".equals(name)) {
                attributes.put("langfuse.trace.metadata.visitTrace", metadata.get("visitTrace"));
            }
        } else {
            addMetadata(attributes, "langfuse.trace.metadata.", metadata);
        }
        PendingSpan root = new PendingSpan(rootId, null, name, "chain", Instant.now(), input);
        traces.put(id, new ActiveTrace(root, Map.copyOf(attributes), experiment == null && tags != null && tags.contains("eval"),
                new ConcurrentLinkedQueue<>(), new AtomicInteger()));
        return new TraceContext(id, rootId);
    }

    @Override
    public void finishVisit(TraceContext ctx, Checklist template, FilledChecklist filled, Map<String, Object> summary) {
        if (experiment == null) {
            PipelineTracer.super.finishVisit(ctx, template, filled, summary);
        } else {
            closeTrace(ctx, VisitExperiment.output(template, filled), Map.of());
        }
    }

    @Override
    public void finishTrace(TraceContext ctx, Object output, Map<String, Object> metadata) {
        if (experiment != null) {
            output = output instanceof Map<?, ?> map && map.containsKey("error")
                    ? Map.of("error", true) : Map.of("completed", true);
        }
        closeTrace(ctx, output, metadata);
    }

    private void closeTrace(TraceContext ctx, Object output, Map<String, Object> metadata) {
        if (ctx == null || !ctx.isActive()) return;
        ActiveTrace trace = traces.remove(ctx.traceId());
        if (trace == null) return;
        if (experiment == null && !trace.includeContent() && "site-visit-checklist".equals(trace.root().name())
                && output instanceof Map<?, ?> summary) {
            var visit = new LinkedHashMap<Object, Object>(summary);
            visit.put("draftCalls", trace.draftCalls().get());
            output = visit;
        }
        String level = output instanceof Map<?, ?> result && result.containsKey("error") ? "ERROR" : "DEFAULT";
        List<Map<String, Object>> completed = new ArrayList<>();
        completed.add(completeSpan(ctx.traceId(), trace, trace.root(), Instant.now(), output, level, null, metadata, Map.of()));
        completed.addAll(trace.completed());
        for (int i = 0; i < completed.size(); i += EXPORT_BATCH_SIZE) {
            exportSpans(completed.subList(i, Math.min(i + EXPORT_BATCH_SIZE, completed.size())));
        }
    }

    @Override
    public TraceContext startSpan(TraceContext parent, String name, Object input, Map<String, Object> metadata) {
        if (parent == null || !parent.isActive()) return TraceContext.noop();
        String id = spanId();
        String type = name.contains("verification") ? "guardrail" : "chain";
        PendingSpan span = new PendingSpan(id, parent.parentObservationId(), name, type, Instant.now(), input);
        spans.put(id, span.withMetadata(metadata));
        return parent.withParent(id);
    }

    @Override
    public void finishSpan(TraceContext ctx, Object output, String level, String message, Map<String, Object> metadata) {
        if (ctx == null || !ctx.isActive()) return;
        PendingSpan span = spans.remove(ctx.parentObservationId());
        ActiveTrace trace = traces.get(ctx.traceId());
        if (span == null || trace == null) return;
        trace.completed().add(completeSpan(ctx.traceId(), trace, span, Instant.now(), output, level, message, metadata, Map.of()));
    }

    @Override
    public void recordGeneration(TraceContext parent, String name, String model, Map<String, Object> modelParameters,
                                 Object input, Object output, TokenUsage usage, Instant start, Instant end,
                                 String level, String message, Map<String, Object> metadata) {
        if (parent == null || !parent.isActive()) return;
        ActiveTrace trace = traces.get(parent.traceId());
        if (trace == null) return;
        // Count logical model requests, including interrupted requests. Redis hits never reached the provider.
        if ((name.startsWith("stage4-synthesize-block-") || name.equals("stage4-complete-items"))
                && (metadata == null || !Boolean.TRUE.equals(metadata.get("cached")))) {
            trace.draftCalls().incrementAndGet();
        }
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put(OBS + "model.name", model);
        if (modelParameters != null) {
            if (experiment != null) {
                name = Objects.toString(modelParameters.get("schema_name"), "generation");
                modelParameters = Map.of("reasoning_effort", Objects.toString(modelParameters.get("reasoning_effort"), ""),
                        "prompt_sha256", Objects.toString(modelParameters.get("prompt_sha256"), ""));
            }
            attributes.put(OBS + "model.parameters", json(modelParameters));
        } else if (experiment != null) {
            name = "generation";
        }
        if (experiment != null && metadata != null && metadata.get("cached") instanceof Boolean cached) {
            attributes.put(OBS + "metadata.cached", cached);
        }
        if (usage != null) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            // Langfuse usage buckets are exclusive. Provider prompt caching still incurs a charge.
            if (usage.inputTokens() != null) counts.put("input", usage.inputTokens() - usage.cachedInputTokens());
            if (usage.cachedInputTokens() > 0) counts.put("input_cached_tokens", usage.cachedInputTokens());
            if (usage.outputTokens() != null) counts.put("output", usage.outputTokens());
            if (usage.totalTokens() != null) counts.put("total", usage.totalTokens());
            if (!counts.isEmpty()) attributes.put(OBS + "usage_details", json(counts));
        }
        // Live visit evidence can contain personal data. Only fixture evaluations carry raw model payloads.
        boolean includeContent = trace.includeContent();
        if (!includeContent) name = name.split(":", 2)[0];
        PendingSpan generation = new PendingSpan(spanId(), parent.parentObservationId(), name, "generation",
                start == null ? Instant.now() : start, includeContent ? input : Map.of("capture", "redacted"));
        trace.completed().add(completeSpan(parent.traceId(), trace, generation, end == null ? Instant.now() : end,
                includeContent ? output : Map.of("responsePresent", output != null), level, message, metadata, attributes));
    }

    @Override
    public void recordScore(String traceId, String observationId, String name, double value, String comment) {
        if (!isEnabled() || traceId == null || traceId.isBlank()) return;
        Map<String, Object> score = new LinkedHashMap<>();
        score.put("id", UUID.randomUUID().toString());
        score.put("traceId", traceId);
        score.put("name", name);
        score.put("value", value);
        score.put("dataType", "NUMERIC");
        score.put("environment", properties.environment());
        if (observationId != null) score.put("observationId", observationId);
        if (experiment == null && comment != null && !comment.isBlank()) score.put("comment", comment);
        scores.add(score);
    }

    @Override
    @PreDestroy
    public void flush() {
        if (!isEnabled()) return;
        Map<String, Object> score;
        while ((score = scores.poll()) != null) {
            try {
                authenticatedPost("/api/public/scores").body(score).retrieve().toBodilessEntity();
            } catch (RuntimeException e) {
                log.warn("Langfuse score export failed for {} ({})", score.get("name"), safeError(e));
            }
        }
    }

    private void exportSpans(List<Map<String, Object>> completed) {
        Map<String, Object> resource = Map.of("attributes", List.of(attribute("service.name", "site-visit-copilot")));
        Map<String, Object> scope = Map.of("scope", Map.of("name", "site-visit-copilot"), "spans", completed);
        Map<String, Object> payload = Map.of("resourceSpans", List.of(Map.of("resource", resource, "scopeSpans", List.of(scope))));
        try {
            JsonNode response = authenticatedPost("/api/public/otel/v1/traces")
                    .header("x-langfuse-ingestion-version", "4").body(payload).retrieve().body(JsonNode.class);
            if (response != null && response.path("partialSuccess").path("rejectedSpans").asLong() > 0) {
                log.warn("Langfuse rejected {} spans", response.path("partialSuccess").path("rejectedSpans").asLong());
            }
        } catch (RuntimeException e) {
            log.warn("Langfuse trace export failed for {} spans ({})", completed.size(), safeError(e));
        }
    }

    private RestClient.RequestBodySpec authenticatedPost(String path) {
        return restClient.post().uri(path).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.secretKey()).header(PROJECT_HEADER, projectId());
    }

    private synchronized String projectId() {
        if (projectId != null) return projectId;
        String keys = properties.publicKey() + ":" + properties.secretKey();
        String authorization = "Basic " + Base64.getEncoder().encodeToString(keys.getBytes(StandardCharsets.UTF_8));
        JsonNode response = restClient.get().uri("/api/public/projects")
                .header(HttpHeaders.AUTHORIZATION, authorization).retrieve().body(JsonNode.class);
        if (response == null || response.path("data").size() != 1
                || response.path("data").path(0).path("id").asText().isBlank()) {
            throw new IllegalStateException("Langfuse credentials must identify one project");
        }
        projectId = response.path("data").path(0).path("id").asText();
        return projectId;
    }

    private Map<String, Object> completeSpan(String traceId, ActiveTrace trace, PendingSpan span, Instant end,
                                             Object output, String level, String message, Map<String, Object> metadata,
                                             Map<String, Object> additional) {
        Map<String, Object> attributes = new LinkedHashMap<>(trace.attributes());
        attributes.put(OBS + "type", span.type());
        if (experiment == null || span.parentId() == null) {
            if (span.input() != null) attributes.put(OBS + "input", json(span.input()));
            if (output != null) attributes.put(OBS + "output", json(output));
        }
        if (experiment == null) {
            // Stage exceptions can include source text or filenames. Keep only fixed generation statuses.
            if (message != null && (trace.includeContent() || "generation".equals(span.type()))) {
                attributes.put(OBS + "status_message", message);
            }
            addMetadata(attributes, OBS + "metadata.", span.metadata());
            addMetadata(attributes, OBS + "metadata.", metadata);
        }
        if (level != null) attributes.put(OBS + "level", level);
        attributes.putAll(additional);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traceId", traceId);
        result.put("spanId", span.id());
        if (span.parentId() != null) result.put("parentSpanId", span.parentId());
        result.put("name", span.name());
        result.put("kind", 1);
        result.put("startTimeUnixNano", nanos(span.start()));
        result.put("endTimeUnixNano", nanos(end));
        result.put("attributes", attributes.entrySet().stream().map(entry -> attribute(entry.getKey(), entry.getValue())).toList());
        if ("ERROR".equals(level)) result.put("status", Map.of("code", 2));
        return result;
    }

    private static Map<String, Object> attribute(String key, Object value) {
        if (value instanceof List<?> values) {
            return Map.of("key", key, "value", Map.of("arrayValue", Map.of("values", values.stream()
                    .map(element -> Map.of("stringValue", String.valueOf(element))).toList())));
        }
        return Map.of("key", key, "value", Map.of("stringValue", String.valueOf(value)));
    }

    private static void addMetadata(Map<String, Object> attributes, String prefix, Map<String, Object> metadata) {
        if (metadata != null) metadata.forEach((key, value) -> attributes.put(prefix + key, value));
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return "\"unavailable\"";
        }
    }

    private static String safeError(RuntimeException e) {
        return e instanceof RestClientResponseException response ? "HTTP " + response.getStatusCode().value()
                : e.getClass().getSimpleName();
    }

    private static String nanos(Instant time) {
        return Long.toString(time.getEpochSecond() * 1_000_000_000L + time.getNano());
    }

    private static String uuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String spanId() {
        return uuid().substring(0, 16);
    }

    private record ActiveTrace(PendingSpan root, Map<String, Object> attributes, boolean includeContent,
                               Queue<Map<String, Object>> completed, AtomicInteger draftCalls) {}

    private record PendingSpan(String id, String parentId, String name, String type, Instant start,
                               Object input, Map<String, Object> metadata) {
        private PendingSpan(String id, String parentId, String name, String type, Instant start, Object input) {
            this(id, parentId, name, type, start, input, Map.of());
        }

        private PendingSpan withMetadata(Map<String, Object> metadata) {
            return new PendingSpan(id, parentId, name, type, start, input, metadata);
        }
    }
}
