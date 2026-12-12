package de.pitpath.sitevisit.observability;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.LangfuseProperties;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VisitExperimentTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void exportsOnlyAllowlistedValuesAndKeepsGradingSeparate(@TempDir Path temp) throws Exception {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean project = exchange.getRequestMethod().equals("GET");
            if (!project) requests.add(mapper.readTree(exchange.getRequestBody()));
            byte[] response = (project ? "{\"data\":[{\"id\":\"project\"}]}" : "{}").getBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var properties = new LangfuseProperties(true, "http://127.0.0.1:" + server.getAddress().getPort(),
                    "public", "private", "test", "release");
            var file = temp.resolve("experiment.json");
            var item = new VisitExperiment.Item("item", "version", "development", "digest");
            mapper.writeValue(file.toFile(), new VisitExperiment("run", "pilot", "dataset", Map.of(), Map.of("case-09", item)));
            var client = new LangfuseClient(properties, mapper, file.toString());
            Map<String, Object> privateData = Map.of("note", "PRIVATE");
            assertThatThrownBy(() -> client.startTrace("site-visit-checklist", "pilot",
                    List.of("eval", "case-22"), null, Map.of())).isInstanceOf(IllegalArgumentException.class);
            var visit = client.startTrace("site-visit-checklist", "pilot", List.of("eval", "case-09"), privateData, privateData);
            var stage = client.startSpan(visit, "stage-2-image-analysis", privateData, privateData);
            client.recordGeneration(stage, "image:PRIVATE.jpg", "vision", Map.of("schema_name", "photo", "note", "PRIVATE"),
                    privateData, privateData, null, null, null, "DEFAULT", "PRIVATE", Map.of("cached", true));
            client.finishSpan(stage, privateData, "DEFAULT", "PRIVATE", privateData);
            var template = mapper.readValue("""
                    {"blocks":[{"segments":[{"items":[{"id":"q","type":"Radio","parts":[{"id":"p","text":"yes"}]},
                        {"id":"r","type":"Freetext"}]}]}]}
                    """, Checklist.class);
            var filled = mapper.readValue("""
                    {"items":{"q":{"status":"filled","value":"yes","note":"PRIVATE"},
                    "r":{"status":"filled","value":"PRIVATE","evidence":[{"type":"photo","file":"PRIVATE.jpg"}]}}}
                    """, FilledChecklist.class);
            client.finishVisit(visit, template, filled, privateData);
            var grading = client.startTrace("checklist-grading", "pilot", List.of("grading", "case-09"),
                    privateData, Map.of("visitTrace", visit.traceId()));
            client.finishTrace(grading, privateData, privateData);
            client.recordScore(visit.traceId(), null, "accuracy", 1, "PRIVATE");
            client.flush();
            assertThat(requests).hasSize(3);
            assertThat(requests.toString()).doesNotContain("PRIVATE");
            var spans = requests.getFirst().at("/resourceSpans/0/scopeSpans/0/spans");
            assertThat(spans.size()).isEqualTo(3);
            for (var span : spans) {
                Map<String, String> attrs = new HashMap<>();
                span.get("attributes").forEach(a -> attrs.put(a.get("key").asText(), a.at("/value/stringValue").asText()));
                assertThat(attrs).containsEntry("langfuse.experiment.item.root_observation_id", visit.parentObservationId())
                        .containsEntry("langfuse.experiment.item.version", "version");
                if (!span.has("parentSpanId")) {
                    var fields = mapper.readTree(attrs.get("langfuse.observation.output")).get("fields");
                    assertThat(fields.at("/q/optionIds/0").asText()).isEqualTo("p");
                    assertThat(fields.at("/r/evidenceCount").asInt()).isEqualTo(1);
                }
            }
            assertThat(requests.get(1).toString()).contains(visit.traceId()).doesNotContain("langfuse.experiment.");
            assertThat(requests.getLast().has("comment")).isFalse();

            var live = new LangfuseClient(properties, mapper, "");
            var active = live.startTrace("site-visit-checklist", "session", List.of("visit"), Map.of(), Map.of());
            var draft = live.startSpan(active, "stage-4-checklist-synthesis", Map.of(), Map.of());
            for (boolean cached : List.of(true, false)) {
                live.recordGeneration(draft, "stage4-synthesize-block-0:PRIVATE", "text", Map.of(), privateData,
                        privateData, cached ? PipelineTracer.TokenUsage.empty() : new PipelineTracer.TokenUsage(50, 5, 55, 30),
                        null, null, "DEFAULT", null, Map.of("cached", cached));
            }
            live.finishSpan(draft, null, "WARNING", "PRIVATE", Map.of());
            live.finishTrace(active, Map.of("status", "superseded"), Map.of());
            var sent = requests.getLast().at("/resourceSpans/0/scopeSpans/0/spans");
            assertThat(sent.size()).isEqualTo(4);
            assertThat(sent.toString()).doesNotContain("PRIVATE");
            assertThat(attribute(sent.get(0), "output").path("draftCalls").asInt()).isOne();
            assertThat(attribute(sent.get(2), "usage_details"))
                    .isEqualTo(mapper.valueToTree(Map.of("input", 20, "input_cached_tokens", 30, "output", 5, "total", 55)));
        } finally {
            server.stop(0);
        }
    }

    private JsonNode attribute(JsonNode span, String suffix) throws Exception {
        for (var a : span.path("attributes")) {
            if (a.path("key").asText().equals("langfuse.observation." + suffix)) {
                return mapper.readTree(a.at("/value/stringValue").asText());
            }
        }
        throw new AssertionError("Missing observation attribute " + suffix);
    }
}
