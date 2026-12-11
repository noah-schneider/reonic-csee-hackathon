package de.pitpath.sitevisit.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.openai")
public record OpenAiProperties(
        String apiKey,
        String baseUrl,
        String textModel,
        String visionModel,
        String ocrModel,
        String sttModel,
        String reasoningEffort,
        int timeoutSeconds,
        int maxRetries
) {
    public OpenAiProperties {
        apiKey = PropertyValues.unquote(apiKey);
        baseUrl = PropertyValues.unquote(baseUrl);
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? "https://api.openai.com/v1" : baseUrl.replaceAll("/+$", "");
        textModel = (textModel == null || textModel.isBlank()) ? "gpt-6.2-sol" : textModel;
        visionModel = (visionModel == null || visionModel.isBlank()) ? "gpt-6.2-astra" : visionModel;
        ocrModel = (ocrModel == null || ocrModel.isBlank()) ? visionModel : ocrModel;
        sttModel = (sttModel == null || sttModel.isBlank()) ? "gpt-4o-mini-transcribe" : sttModel;
        reasoningEffort = (reasoningEffort == null || reasoningEffort.isBlank()) ? "medium" : reasoningEffort;
        timeoutSeconds = timeoutSeconds <= 0 ? 180 : timeoutSeconds;
        maxRetries = maxRetries <= 0 ? 3 : maxRetries;
    }

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }
}
