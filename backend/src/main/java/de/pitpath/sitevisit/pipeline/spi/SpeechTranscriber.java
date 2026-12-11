package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.observability.TraceContext;

public interface SpeechTranscriber {

    String strategyName();

    String transcribe(byte[] audioBytes, String filename, String contentType, TraceContext traceContext);
}
