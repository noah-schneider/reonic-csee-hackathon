package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpenAiCancellationTest {
    @Test
    void interruptedHttpCallEndsWithOneWarningAndNoRetry() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                attempts.incrementAndGet();
                received.countDown();
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var tracer = mock(PipelineTracer.class);
            var properties = new OpenAiProperties("test", "http://127.0.0.1:" + server.getAddress().getPort(),
                    null, null, null, null, null, 15, 3, null, null, true, null, null);
            var client = new OpenAiClient(properties, new ObjectMapper(), new AiResponseCache(null, null), tracer);
            var task = new FutureTask<>(() -> client.chatJson("model", "system", "question", "block", Map.of(),
                    "low", TraceContext.noop(), "stage4-synthesize-block-0", null));
            var worker = Thread.startVirtualThread(task);
            assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
            worker.interrupt();
            assertThatThrownBy(() -> task.get(3, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class).cause().hasMessage("Model request interrupted");
            verify(tracer).recordGeneration(any(), eq("stage4-synthesize-block-0"), any(), any(), any(), isNull(),
                    eq(PipelineTracer.TokenUsage.empty()), any(), any(), eq("WARNING"), eq("interrupted"),
                    eq(Map.of("cached", false, "attempt", 1, "interrupted", true)));
            verifyNoMoreInteractions(tracer);
            assertThat(attempts.get()).isOne();
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
