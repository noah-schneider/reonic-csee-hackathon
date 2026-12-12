package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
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
                "schema_name", schemaName,
                "prompt_sha256", cache.computeKey("prompt", messages.getFirst().get("content").toString())
        );

        // Individual stages supply their version key. Bind it to the whole request as well,
        // including actual image bytes and the resolved effort, before any lookup or write.
        if (cacheKey != null) {
            cacheKey = requestKey(cacheKey, model, effectiveEffort, messages, schemaName, jsonSchema);
            Optional<String> cached = cache.get(cacheKey);
            if (cached.isPresent()) {
                try {
                    JsonNode parsed = objectMapper.readTree(cached.get());
                    usage(schemaName, model, effectiveEffort, start, 0, null, cacheKey);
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
        payload.put("reasoning_effort", effectiveEffort);
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of(
                        "name", schemaName,
                        "strict", true,
                        "schema", jsonSchema
                )
        ));

        Exception lastError = null;
        int attempts = 0;
        for (int attempt = 0; attempt < properties.maxRetries(); attempt++) {
            if (Thread.currentThread().isInterrupted()) break;
            attempts++;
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
                usage(schemaName, model, effectiveEffort, start, attempt + 1, root.path("usage"), cacheKey);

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
                boolean exhausted = quotaExhausted(ex);
                if (!RETRYABLE_STATUSES.contains(status.value()) || exhausted) {
                    tracer.recordGeneration(
                            traceCtx, generationName, model, modelParams, traceInput, null,
                            TokenUsage.empty(), start, Instant.now(), "ERROR",
                            exhausted ? "HTTP 429 (quota exhausted)" : "HTTP " + status.value(),
                            Map.of("httpStatus", status.value())
                    );
                    if (exhausted) throw new QuotaExceeded(ex);
                    throw new IllegalStateException("OpenAI API error HTTP " + status.value(), ex);
                }
                if (attempt + 1 < properties.maxRetries()) sleepBackoff(attempt, apiFailure(ex));
            } catch (Exception ex) {
                lastError = ex;
                if (ex.getCause() instanceof InterruptedException) Thread.currentThread().interrupt();
                if (Thread.currentThread().isInterrupted()) break;
                if (attempt + 1 < properties.maxRetries()) sleepBackoff(attempt, apiFailure(ex));
            }
        }

        if (Thread.currentThread().isInterrupted()) {
            // A cancellation during a retry delay still represents one logical request.
            if (attempts > 0) {
                tracer.recordGeneration(traceCtx, generationName, model, modelParams, traceInput, null,
                        TokenUsage.empty(), start, Instant.now(), "WARNING", "interrupted",
                        Map.of("cached", false, "attempt", attempts, "interrupted", true));
            }
            throw new IllegalStateException("Model request interrupted", lastError);
        }

        tracer.recordGeneration(
                traceCtx, generationName, model, modelParams, traceInput, null,
                TokenUsage.empty(), start, Instant.now(), "ERROR",
                lastError != null ? apiFailure(lastError) : "unknown error",
                Map.of("retriesExhausted", true)
        );
        throw new IllegalStateException("OpenAI call failed after retries (" + generationName + ")", lastError);
    }

    String requestKey(String version, String model, String effort, Object messages, String schemaName, Object schema) {
        try {
            var json = objectMapper.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
            return cache.computeKey("chat-v2", json.writeValueAsString(List.of(
                    properties.baseUrl(), version, model, effort, schemaName, schema, messages)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot fingerprint model request", e);
        }
    }

    private void usage(String stage, String model, String effort, Instant start, int attempts, JsonNode tokens, String key) {
        if (!log.isDebugEnabled()) return;
        log.debug("AI_USAGE stage={} model={} effort={} ms={} attempts={} input={} cached={} output={} key={}",
                stage, model, effort, Duration.between(start, Instant.now()).toMillis(), attempts,
                tokens == null ? 0 : tokens.path("prompt_tokens").asInt(-1),
                tokens == null ? 0 : tokens.path("prompt_tokens_details").path("cached_tokens").asInt(),
                tokens == null ? 0 : tokens.path("completion_tokens").asInt(-1), key);
    }

    public String transcribeAudio(
            String model,
            byte[] audioBytes,
            String filename,
            String contentType,
            TraceContext traceCtx,
            String generationName
    ) {
        return transcribeAudio(model, audioBytes, filename, contentType, traceCtx, generationName, true);
    }

    /** Transient input flows can opt out of persisting transcription content. */
    public String transcribeAudio(
            String model,
            byte[] audioBytes,
            String filename,
            String contentType,
            TraceContext traceCtx,
            String generationName,
            boolean cacheResponse
    ) {
        Instant start = Instant.now();
        String cacheKey = cacheResponse ? cache.computeKey("stt:" + model, filename, String.valueOf(audioBytes.length),
                Integer.toHexString(Arrays.hashCode(audioBytes))) : null;
        Optional<String> cached = cacheResponse ? cache.get(cacheKey) : Optional.empty();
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
            if (cacheResponse) cache.put(cacheKey, text);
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

    public static final class QuotaExceeded extends IllegalStateException {
        private QuotaExceeded(RestClientResponseException cause) {
            super("Upstream API quota or spending limit reached.", cause);
        }
    }

    // Both rate limiting and exhausted budgets use HTTP 429. Only retry the former.
    boolean quotaExhausted(RestClientResponseException response) {
        if (response.getStatusCode().value() != 429) return false;
        try {
            var error = objectMapper.readTree(response.getResponseBodyAsByteArray()).path("error");
            return "insufficient_quota".equals(error.path("type").asText())
                    || Set.of("insufficient_quota", "api_key_spend_limit_exceeded").contains(error.path("code").asText());
        } catch (java.io.IOException ignored) {
            return false;
        }
    }

    private String apiFailure(Exception error) {
        if (error instanceof RestClientResponseException response) {
            if (quotaExhausted(response)) return "HTTP 429 (quota exhausted)";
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
        int cached = usageNode.path("prompt_tokens_details").path("cached_tokens").asInt();
        return new TokenUsage(in, out, total, in != null && cached > 0 && cached <= in ? cached : 0);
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
