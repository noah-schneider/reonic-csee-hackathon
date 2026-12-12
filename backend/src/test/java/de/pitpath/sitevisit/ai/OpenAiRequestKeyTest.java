package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OpenAiRequestKeyTest {
    private final OpenAiClient client = new OpenAiClient(
            new OpenAiProperties(null, null, null, null, null, null, null, 0, 0, null, null, true, null, null),
            new ObjectMapper(), new AiResponseCache(null, null), mock(PipelineTracer.class));

    private String key(String model, String effort, String data) {
        return client.requestKey("version", model, effort, List.of(Map.of("image_url", data)), "review", Map.of());
    }

    @Test
    void changingTheReviewInstructionsOrRequiredFieldsInvalidatesOldDecisions() {
        String old = client.requestKey("version", "model", "medium", List.of("original"), "review", Map.of());
        assertThat(old).isNotEqualTo(client.requestKey("version", "model", "medium",
                        List.of("updated"), "review", Map.of()))
                .isNotEqualTo(client.requestKey("version", "model", "medium",
                        List.of("original"), "review", Map.of("required", List.of("effect"))));
    }

    @Test
    void neverReusesAResponseAcrossModelsEffortsOrSourceRevisions() {
        String actual = key("model-a", "medium", "image-one");
        assertThat(actual).isEqualTo(key("model-a", "medium", "image-one"))
                .isNotEqualTo(key("model-b", "medium", "image-one"))
                .isNotEqualTo(key("model-a", "high", "image-one"))
                .isNotEqualTo(key("model-a", "medium", "image-two"))
                .doesNotContain("image-one");
    }
}
