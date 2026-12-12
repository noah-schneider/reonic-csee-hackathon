package de.pitpath.sitevisit.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.OpenAiProperties;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClientResponseException;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiQuotaTest {
    private final OpenAiClient client = new OpenAiClient(
            new OpenAiProperties(null, null, null, null, null, null, null, 0, 0, null, null, true, null, null),
            new ObjectMapper(), null, null);

    @Test
    void distinguishesBudgetFailuresFromTemporaryRateLimitsWithoutReadingFreeText() {
        assertThat(exhausted("{\"code\":\"api_key_spend_limit_exceeded\"}")).isTrue();
        assertThat(exhausted("{\"type\":\"insufficient_quota\"}")).isTrue();
        assertThat(exhausted("{\"code\":\"rate_limit_exceeded\",\"message\":\"insufficient_quota\"}")).isFalse();
        assertThat(exhausted("not JSON")).isFalse();
    }

    private boolean exhausted(String error) {
        byte[] body = ("{\"error\":" + error + "}").getBytes(StandardCharsets.UTF_8);
        return client.quotaExhausted(new RestClientResponseException("limit", 429, "Too Many Requests",
                null, body, StandardCharsets.UTF_8));
    }
}
