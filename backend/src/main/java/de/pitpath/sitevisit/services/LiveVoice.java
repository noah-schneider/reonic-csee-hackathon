package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.AppProperties;
import de.pitpath.sitevisit.config.OpenAiProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

/** Binary frames carry mono PCM16LE at 24 kHz. Only the server can send model commands. */
@Configuration
@EnableWebSocket
public class LiveVoice extends AbstractWebSocketHandler implements WebSocketConfigurer {
    private static final Logger log = LoggerFactory.getLogger(LiveVoice.class);
    private final ObjectMapper json;
    private final OpenAiProperties openai;
    private final VoiceChecklist checklist;
    private final VisitService visits;
    private final String[] origins;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<String, Call> active = new ConcurrentHashMap<>();
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor();
    @Value("${VOICE_MAX_CALLS:12}") int maxCalls;
    @Value("${VOICE_MAX_SECONDS:900}") int maxSeconds;
    @Value("${VOICE_MODEL:gpt-live-1.1}") String model;
    @Value("${VOICE_DELEGATE:gpt-6-luna}") String delegate;

    public LiveVoice(ObjectMapper json, OpenAiProperties openai, VoiceChecklist checklist, VisitService visits,
                     AppProperties app) {
        this.json = json;
        this.openai = openai;
        this.checklist = checklist;
        this.visits = visits;
        this.origins = app.corsAllowedOrigins().split(",");
        clock.scheduleWithFixedDelay(() -> active.values().forEach(Call::expire), 1, 1, TimeUnit.SECONDS);
    }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/api/v1/talk").setAllowedOriginPatterns(origins);
    }
    @PreDestroy void shutdown() {
        clock.shutdownNow();
        active.values().forEach(c -> c.end("end",""));
        http.shutdown();
    }
    @Override public synchronized void afterConnectionEstablished(WebSocketSession peer) throws Exception {
        if (!openai.isConfigured() || active.size() >= maxCalls) {
            peer.sendMessage(new TextMessage(json.writeValueAsString(Map.of("type","error","text",
                    openai.isConfigured() ? "All voice lines are busy. Try again shortly." : "Voice is unavailable on this server."))));
            peer.close();
            return;
        }
        active.put(peer.getId(), new Call(peer));
    }
    @Override protected void handleTextMessage(WebSocketSession peer, TextMessage message) throws Exception {
        Call call = active.get(peer.getId());
        if (call == null) return;
        var input = json.readTree(message.getPayload());
        switch (input.path("type").asText()) {
            case "start" -> call.connect(input);
            case "stop" -> call.end("end", "");
            case "mute" -> call.muted = input.path("muted").asBoolean();
        }
    }
    @Override protected void handleBinaryMessage(WebSocketSession peer, BinaryMessage message) {
        var call = active.get(peer.getId());
        if (call == null || !call.ready) return;
        ByteBuffer data = message.getPayload();
        if (data.remaining() == 0 || data.remaining() > 12000 || data.remaining() % 2 != 0) return;
        byte[] pcm = new byte[data.remaining()];
        if (!call.muted) data.get(pcm);
        call.up(Map.of("type","session.input_audio.append","audio", Base64.getEncoder().encodeToString(pcm)));
    }
    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Call call = active.remove(session.getId());
        if (call != null) call.end("end","");
    }

    // GPT-Live can start an acknowledgement before the function even runs. Discard that
    // audio and its captions together. Never queue them for playback after the result.
    static final class Playback {
        private String waitingFor;
        private long started;

        boolean suppress(JsonNode event, long now) {
            String type = event.path("type").asText();
            if ("session.delegation.created".equals(type)) {
                var delegation = event.path("delegation");
                if ("responses".equals(delegation.path("target").asText())) {
                    waitingFor = delegation.path("id").asText(null);
                    started = now;
                }
            }
            // A missing terminal event must not silence the rest of the call.
            if (waitingFor != null && now - started >= TimeUnit.SECONDS.toNanos(12)) waitingFor = null;
            return waitingFor != null && ("session.output_audio.delta".equals(type)
                    || "session.output_transcript.delta".equals(type));
        }

        void finished(String delegation) {
            if (delegation.equals(waitingFor)) waitingFor = null;
        }
    }

    private final class Call implements WebSocket.Listener {
        final WebSocketSession peer;
        final long created = System.nanoTime();
        volatile long activity = created;
        volatile boolean ready, ended, muted;
        volatile WebSocket remote;
        LiveTools tools;
        Map<String, Object> initial;
        final StringBuilder buffer = new StringBuilder();
        final VoiceCommands commands = new VoiceCommands();
        final Playback playback = new Playback();
        private ScheduledFuture<?> command;
        final Set<String> completed = new HashSet<>();
        final Map<String,List<Map<String, Object>>> outputs = new HashMap<>();
        final CompletableFuture<Void> finalized = new CompletableFuture<>();
        Call(WebSocketSession peer) { this.peer = peer; }

        void connect(JsonNode start) {
            if (tools != null || ended) return;
            try {
                tools = new LiveTools(checklist, visits, json, this::send, start);
                initial = tools.session(model, delegate, start.path("inVisit").asBoolean());
                URI uri = URI.create(openai.baseUrl().replaceFirst("^http","ws") + "/live/sessions");
                http.newWebSocketBuilder().header("Authorization","Bearer " + openai.apiKey())
                        .connectTimeout(Duration.ofSeconds(10)).buildAsync(uri, this)
                        .exceptionally(e -> { fail(e); return null; });
            } catch (Exception e) { fail(e); }
        }
        @Override public void onOpen(WebSocket ws) {
            remote = ws;
            if (ended) { ws.abort(); return; }
            up(Map.of("type","session.start","session",initial));
            ws.request(1);
        }

        void expire() {
            long now = System.nanoTime();
            if (!ready && now - created > TimeUnit.SECONDS.toNanos(18)) end("error","Couldn’t connect to voice.");
            else if (now - activity > TimeUnit.SECONDS.toNanos(60) || now - created > TimeUnit.SECONDS.toNanos(maxSeconds))
                end("end","Conversation ended.");
        }

        synchronized void up(Object payload) {
            if (ended || remote == null) return;
            try {
                remote.sendText(json.writeValueAsString(payload), true).orTimeout(4, TimeUnit.SECONDS).join();
            } catch (Exception e) { fail(e); }
        }
        void send(Map<String, ?> event) {
            if ("end".equals(event.get("type"))) { end("end",""); return; }
            try { down(new TextMessage(json.writeValueAsString(event))); }
            catch (Exception e) { fail(e); }
        }
        synchronized void down(WebSocketMessage<?> message) {
            if (!ended && peer.isOpen()) {
                try { peer.sendMessage(message); }
                catch (IOException | IllegalStateException e) { end("error","Connection lost. Check recent answers."); }
            }
        }
        synchronized void end(String type, String reason) {
            if (ended) return;
            ended = true;
            ready = false;
            active.remove(peer.getId());
            if (command != null) command.cancel(false);
            if (remote != null && !remote.isOutputClosed()) {
                var socket = remote;
                try {
                    if (!finalized.isDone()) socket.sendText("{\"type\":\"session.close\"}",true);
                    finalized.orTimeout(4, TimeUnit.SECONDS).whenComplete((done,error) -> {
                        if (error == null) socket.sendClose(WebSocket.NORMAL_CLOSURE, "end");
                        else socket.abort();
                    });
                } catch (Exception e) { socket.abort(); }
            }
            if (peer.isOpen()) {
                try {
                    peer.sendMessage(new TextMessage(json.writeValueAsString(Map.of("type",type,"text",reason))));
                    peer.close();
                } catch (IOException | IllegalStateException ignored) { /* peer already disconnected */ }
            }
        }
        void fail(Throwable error) {
            log.warn("Voice connection failed ({})", error.getClass().getSimpleName());
            end("error","Voice disconnected. Restart to check saved answers.");
        }
        @Override public void onError(WebSocket ws, Throwable error) { fail(error); }
        @Override public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
            end("error","Voice disconnected. Restart to check saved answers.");
            return null;
        }
        @Override public CompletionStage<?> onText(WebSocket ws, CharSequence chars, boolean last) {
            buffer.append(chars);
            if (last) {
                try {
                    var event = json.readTree(buffer.toString());
                    if ("session.closed".equals(event.path("type").asText())) finalized.complete(null);
                    if (!ended) receive(event);
                }
                catch (Exception e) { fail(e); }
                buffer.setLength(0);
            }
            ws.request(1);
            return null;
        }

        private synchronized void hear(JsonNode event, String delta) {
            if (ended || muted) return;
            tools.heard(delta);
            var action = commands.append(delta, event.path("start_ms").asLong(), event.path("end_ms").asLong());
            if (command != null) command.cancel(false);
            if (action == VoiceCommands.Action.NONE) return;
            // Wait briefly for a continuation such as "stop asking about the roof".
            // Explicit controls must not depend on a model deciding to call a function.
            UUID visit = tools.editing();
            command = clock.schedule(() -> {
                if (action == VoiceCommands.Action.END) end("end", "");
                else if (visit != null) send(Map.of("type","checklist","visit",visit));
            }, 550, TimeUnit.MILLISECONDS);
        }

        void receive(JsonNode event) throws Exception {
            if (playback.suppress(event, System.nanoTime())) return;
            switch (event.path("type").asText()) {
                case "session.started" -> {
                    ready = true;
                    activity = System.nanoTime();
                    send(Map.of("type","ready"));
                }
                case "session.output_audio.delta" ->
                        down(new BinaryMessage(Base64.getDecoder().decode(event.path("delta").asText())));
                case "session.input_transcript.delta", "session.output_transcript.delta" -> {
                    String delta = event.path("delta").asText();
                    if (delta.isEmpty()) return;
                    boolean user = event.path("type").asText().contains("input");
                    if (user) hear(event, delta);
                    if (!delta.isBlank()) activity = System.nanoTime();
                    send(Map.of("type", user ? "user" : "assistant","text", delta));
                }
                case "response.event" -> delegated(event.path("delegation_id").asText(),event.path("event"));
                case "error" -> {
                    String code = event.path("error").path("code").asText("unknown");
                    log.warn("Live rejected event: {}", code);
                    end("error","Voice is unavailable. Try again later.");
                }
                case "session.closed" -> end("end","");
            }
        }

        void delegated(String delegation, JsonNode nested) throws Exception {
            switch (nested.path("type").asText()) {
                case "response.output_item.done" -> {
                    JsonNode item = nested.path("item");
                    if (!"function_call".equals(item.path("type").asText())) return;
                    String id = item.path("call_id").asText();
                    if (!completed.add(id)) return;
                    Object result;
                    String action = item.path("name").asText();
                    try {
                        result = tools.call(action, json.readTree(item.path("arguments").asText()));
                    } catch (Exception e) {
                        log.warn("Voice action unavailable ({})", e.getClass().getSimpleName());
                        result = "Action failed. Do not claim a save. Check the visit again.";
                        send(Map.of("type","notice","text","Couldn’t complete that request. Please try again."));
                    } finally {
                        if ("save".equals(action) || "undo".equals(action)) send(Map.of("type","settled"));
                    }
                    outputs.computeIfAbsent(delegation, k -> new ArrayList<>()).add(
                            Map.of("type","function_call_output","call_id", id,"output",json.writeValueAsString(result)));
                }
                case "response.completed" -> {
                    var results = outputs.remove(delegation);
                    if (results == null) {
                        playback.finished(delegation);
                        return;
                    }
                    // This is an intermediate response. The delegate still needs the results.
                    for (var output : results) up(Map.of("type","response.item.create","item",output));
                    up(Map.of("type","response.create"));
                }
                case "response.failed", "response.cancelled", "response.incomplete" -> {
                    playback.finished(delegation);
                    outputs.remove(delegation);
                    send(Map.of("type","notice","text","Check the last answer before continuing."));
                }
            }
        }
    }
}
