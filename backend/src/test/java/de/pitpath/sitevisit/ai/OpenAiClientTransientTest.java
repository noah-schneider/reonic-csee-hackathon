package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpenAiClientTransientTest {
    @Test
    void transientTranscriptionDoesNotReadOrWriteCache() {
        AiResponseCache cache = mock(AiResponseCache.class);
        PipelineTracer tracer = mock(PipelineTracer.class);
        OpenAiClient client = new OpenAiClient(new OpenAiProperties(null, null, null, null, null, null, null, 1, 1, null, null, true, null, null),
                new ObjectMapper(), cache, tracer);
        // No API key guarantees this test never sends a network request.
        assertThatThrownBy(() -> client.transcribeAudio("test", new byte[]{1}, "voice.wav", "audio/wav",
                TraceContext.noop(), "transient-test", false)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(cache, tracer);
    }

    @Test
    void existingTranscriptionSignatureRetainsCacheBehavior() {
        AiResponseCache cache = mock(AiResponseCache.class);
        PipelineTracer tracer = mock(PipelineTracer.class);
        when(cache.computeKey(anyString(), any(String[].class))).thenReturn("cached-transcript");
        when(cache.get(any())).thenReturn(Optional.of("Existing cached result"));
        OpenAiClient client = new OpenAiClient(new OpenAiProperties(null, null, null, null, null, null, null, 1, 1, null, null, true, null, null),
                new ObjectMapper(), cache, tracer);
        assertThat(client.transcribeAudio("test", new byte[]{1}, "voice.wav", "audio/wav", TraceContext.noop(), "existing-test"))
                .isEqualTo("Existing cached result");
        verify(cache).get("cached-transcript");
        verify(cache, never()).put(any(), any());
    }
}
