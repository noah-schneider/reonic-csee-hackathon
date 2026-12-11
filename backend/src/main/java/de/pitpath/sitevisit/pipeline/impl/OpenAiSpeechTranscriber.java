package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.spi.SpeechTranscriber;
import org.springframework.stereotype.Component;

@Component
public class OpenAiSpeechTranscriber implements SpeechTranscriber {

    private final OpenAiClient openAiClient;
    private final OpenAiProperties openAiProperties;

    public OpenAiSpeechTranscriber(OpenAiClient openAiClient, OpenAiProperties openAiProperties) {
        this.openAiClient = openAiClient;
        this.openAiProperties = openAiProperties;
    }

    @Override
    public String strategyName() {
        return "openai";
    }

    @Override
    public String transcribe(byte[] audioBytes, String filename, String contentType, TraceContext traceContext) {
        return openAiClient.transcribeAudio(
                openAiProperties.sttModel(),
                audioBytes,
                filename,
                contentType,
                traceContext,
                "stage1-stt:" + filename
        );
    }
}
