package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.PipelineTracer.TokenUsage;
import de.pitpath.sitevisit.observability.TraceContext;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Clean Spring RestClient OpenAI adapter supporting strict JSON Schema structured outputs,
 * reasoning_effort, high-detail vision inputs, audio transcription, Redis SHA-256 caching,
 * retry with exponential backoff, and Langfuse generation tracing.
 */
@Service
public class OpenAiClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiClient.class);
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(408, 409, 429, 500, 502, 503, 504);

    private final OpenAiProperties properties;
    private final ObjectMapper objectMapper;
    private final AiResponseCache cache;
    private final PipelineTracer tracer;
    private final RestClient restClient;

    public OpenAiClient(
            OpenAiProperties properties,
            ObjectMapper objectMapper,
            AiResponseCache cache,
            PipelineTracer tracer
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.cache = cache;
        this.tracer = tracer;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(properties.timeoutSeconds()));

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(factory)
                .build();
    }

    public boolean isConfigured() {
        return properties.isConfigured();
    }

    public JsonNode chatJson(
            String model,
            String systemPrompt,
            String userPrompt,
            String schemaName,
            Map<String, Object> jsonSchema,
            String reasoningEffort,
            TraceContext traceCtx,
            String generationName,
            String cacheKey
    ) {
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        );
        List<Map<String, Object>> traceInput = List.of(
                Map.of("role", "system", "content", truncateForTrace(systemPrompt, 4000)),
                Map.of("role", "user", "content", truncateForTrace(userPrompt, 12000))
        );
        return executeChatJson(model, messages, traceInput, schemaName, jsonSchema, reasoningEffort, traceCtx, generationName, cacheKey);
    }

    public JsonNode visionJson(
            String model,
            String systemPrompt,
            String userText,
            List<ImagePayload> images,
            String detail,
            String schemaName,
            Map<String, Object> jsonSchema,
            String reasoningEffort,
            TraceContext traceCtx,
            String generationName,
            String cacheKey
    ) {
        List<Map<String, Object>> userContent = new ArrayList<>();
        userContent.add(Map.of("type", "text", "text", userText));
        List<String> imageNames = new ArrayList<>();
        for (ImagePayload img : images) {
            String mime = img.contentType() != null ? img.contentType() : "image/jpeg";
            String dataUri = "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(img.bytes());
            userContent.add(Map.of(
                    "type", "image_url",
                    "image_url", Map.of("url", dataUri, "detail", detail != null ? detail : "high")
            ));
            imageNames.add(img.filename());
        }
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userContent)
        );
        // Keep Langfuse trace payload clean & inspectable without bloating megabytes of base64
        List<Map<String, Object>> traceInput = List.of(
                Map.of("role", "system", "content", truncateForTrace(systemPrompt, 4000)),
                Map.of("role", "user", "content", Map.of(
                        "text", truncateForTrace(userText, 6000),
                        "images", imageNames,
                        "detail", detail != null ? detail : "high"
                ))
        );
        return executeChatJson(model, messages, traceInput, schemaName, jsonSchema, reasoningEffort, traceCtx, generationName, cacheKey);
    }

    private JsonNode executeChatJson(
            String model,
            List<Map<String, Object>> messages,
            Object traceInput,
            String schemaName,
            Map<String, Object> jsonSchema,
            String reasoningEffort,
            TraceContext traceCtx,
            String generationName,
            String cacheKey
    ) {
        Instant start = Instant.now();
        String effectiveEffort = (reasoningEffort != null && !reasoningEffort.isBlank())
                ? reasoningEffort
                : properties.reasoningEffort();
        Map<String, Object> modelParams = Map.of(
                "reasoning_effort", effectiveEffort,
                "schema_name", schemaName
        );

        if (cacheKey != null) {
            Optional<String> cached = cache.get(cacheKey);
            if (cached.isPresent()) {
                try {
                    JsonNode parsed = objectMapper.readTree(cached.get());
                    tracer.recordGeneration(
                            traceCtx, generationName, model, modelParams, traceInput, parsed,
                            TokenUsage.empty(), start, Instant.now(), "DEFAULT", "cache_hit",
                            Map.of("cached", true)
                    );
                    return parsed;
                } catch (Exception ignored) {
                }
            }
        }

        if (!properties.isConfigured()) {
            throw new IllegalStateException("OpenAI API key is not configured (set OPENAI_API_KEY or OPENAPI_PLATFORM_KEY)");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", messages);
        if (!"none".equalsIgnoreCase(effectiveEffort)) {
            payload.put("reasoning_effort", effectiveEffort);
        }
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of(
                        "name", schemaName,
                        "strict", true,
                        "schema", jsonSchema
                )
        ));

        Exception lastError = null;
        for (int attempt = 0; attempt < properties.maxRetries(); attempt++) {
            try {
                String rawResponse = restClient.post()
                        .uri("/chat/completions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .body(String.class);

                JsonNode root = objectMapper.readTree(rawResponse);
                String content = root.path("choices").path(0).path("message").path("content").asText();
                JsonNode parsed = objectMapper.readTree(content);
                TokenUsage usage = parseUsage(root.path("usage"));

                if (cacheKey != null) {
                    cache.put(cacheKey, content);
                }

                tracer.recordGeneration(
                        traceCtx, generationName, model, modelParams, traceInput, parsed,
                        usage, start, Instant.now(), "DEFAULT", null,
                        Map.of("cached", false, "attempt", attempt + 1)
                );
                return parsed;
            } catch (RestClientResponseException ex) {
                lastError = ex;
                HttpStatusCode status = ex.getStatusCode();
                if (!RETRYABLE_STATUSES.contains(status.value())) {
                    tracer.recordGeneration(
                            traceCtx, generationName, model, modelParams, traceInput, null,
                            TokenUsage.empty(), start, Instant.now(), "ERROR",
                            "HTTP " + status.value(),
                            Map.of("httpStatus", status.value())
                    );
                    throw new IllegalStateException("OpenAI API error HTTP " + status.value(), ex);
                }
                if (attempt + 1 < properties.maxRetries()) sleepBackoff(attempt, apiFailure(ex));
            } catch (Exception ex) {
                lastError = ex;
                if (attempt + 1 < properties.maxRetries()) sleepBackoff(attempt, apiFailure(ex));
            }
        }

        tracer.recordGeneration(
                traceCtx, generationName, model, modelParams, traceInput, null,
                TokenUsage.empty(), start, Instant.now(), "ERROR",
                lastError != null ? apiFailure(lastError) : "unknown error",
                Map.of("retriesExhausted", true)
        );
        throw new IllegalStateException("OpenAI call failed after retries (" + generationName + ")", lastError);
    }

    public String transcribeAudio(
            String model,
            byte[] audioBytes,
            String filename,
            String contentType,
            TraceContext traceCtx,
            String generationName
    ) {
        Instant start = Instant.now();
        String cacheKey = cache.computeKey("stt:" + model, filename, String.valueOf(audioBytes.length),
                Integer.toHexString(Arrays.hashCode(audioBytes)));
        Optional<String> cached = cache.get(cacheKey);
        if (cached.isPresent()) {
            tracer.recordGeneration(
                    traceCtx, generationName, model, Map.of("response_format", "json"),
                    Map.of("filename", filename, "bytes", audioBytes.length),
                    Map.of("text", cached.get()), TokenUsage.empty(),
                    start, Instant.now(), "DEFAULT", "cache_hit", Map.of("cached", true)
            );
            return cached.get();
        }

        if (!properties.isConfigured()) {
            throw new IllegalStateException("OpenAI API key is not configured for audio transcription");
        }

        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        ByteArrayResource resource = new ByteArrayResource(audioBytes) {
            @Override
            public String getFilename() {
                return filename != null ? filename : "voice_note.m4a";
            }
        };
        multipart.add("file", resource);
        multipart.add("model", model);
        multipart.add("response_format", "json");

        try {
            String raw = restClient.post()
                    .uri("/audio/transcriptions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(multipart)
                    .retrieve()
                    .body(String.class);
            JsonNode node = objectMapper.readTree(raw);
            String text = node.path("text").asText("");
            cache.put(cacheKey, text);
            tracer.recordGeneration(
                    traceCtx, generationName, model, Map.of("response_format", "json"),
                    Map.of("filename", filename, "bytes", audioBytes.length),
                    Map.of("text", text), parseUsage(node.path("usage")),
                    start, Instant.now(), "DEFAULT", null, Map.of("cached", false)
            );
            return text;
        } catch (Exception ex) {
            tracer.recordGeneration(
                    traceCtx, generationName, model, Map.of("response_format", "json"),
                    Map.of("filename", filename, "bytes", audioBytes.length),
                    null, TokenUsage.empty(), start, Instant.now(), "ERROR", apiFailure(ex),
                    Map.of()
            );
            throw new IllegalStateException("Audio transcription failed for " + filename, ex);
        }
    }

    private String apiFailure(Exception error) {
        if (error instanceof RestClientResponseException response) {
            return "HTTP " + response.getStatusCode().value();
        }
        return error.getClass().getSimpleName();
    }

    private TokenUsage parseUsage(JsonNode usageNode) {
        if (usageNode == null || usageNode.isMissingNode() || usageNode.isNull()) {
            return TokenUsage.empty();
        }
        Integer in = tokenCount(usageNode, "prompt_tokens", "input_tokens");
        Integer out = tokenCount(usageNode, "completion_tokens", "output_tokens");
        Integer total = usageNode.has("total_tokens") ? usageNode.get("total_tokens").asInt() : null;
        return new TokenUsage(in, out, total);
    }

    private Integer tokenCount(JsonNode usage, String chatField, String audioField) {
        if (usage.has(chatField)) return usage.get(chatField).asInt();
        return usage.has(audioField) ? usage.get(audioField).asInt() : null;
    }

    private void sleepBackoff(int attempt, String reason) {
        long delayMs = Math.min(30_000L, (long) (2000 * Math.pow(2, attempt)) + (long) (Math.random() * 750));
        log.warn("OpenAI retryable error (attempt {}): {}. Backing off {} ms", attempt + 1, reason, delayMs);
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private String truncateForTrace(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, max) + "... [truncated " + (s.length() - max) + " chars]";
    }

    public record ImagePayload(String filename, String contentType, byte[] bytes) {}
}
