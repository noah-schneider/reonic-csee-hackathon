package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisResult;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import de.pitpath.sitevisit.pipeline.spi.ImageAnalysisPipeline;
import de.pitpath.sitevisit.pipeline.spi.SpeechTranscriber;
import de.pitpath.sitevisit.pipeline.spi.TextClaimExtractor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PipelineExecutionTest {
    private final ImageAnalysisPipeline image = mock(ImageAnalysisPipeline.class);
    private final TextClaimExtractor text = mock(TextClaimExtractor.class);
    private final ChecklistSynthesizer synthesis = mock(ChecklistSynthesizer.class);
    private final List<ImageAnalysisResult> saved = new ArrayList<>();

    private void run() {
        var properties = new PipelineProperties(null, null, null, null, 2, 2, true, true, false, 1);
        var speech = mock(SpeechTranscriber.class);
        when(image.strategyName()).thenReturn(properties.imageStrategy());
        when(text.strategyName()).thenReturn(properties.textStrategy());
        when(synthesis.strategyName()).thenReturn(properties.synthesisStrategy());
        when(speech.strategyName()).thenReturn(properties.sttStrategy());
        var strategies = new PipelineStrategies(properties, List.of(image), List.of(text), List.of(synthesis), List.of(speech));
        new PipelineExecution(strategies, null, null, null).execute(new Checklist("Visit", null, List.of()),
                List.of(), null, List.of(), Map.of(), Map.of(), false, TraceContext.noop(), event -> {}, saved::add);
    }

    @Test
    void retainsPhotoWorkAndPropagatesTheTextFailure() {
        var failure = new IllegalStateException("Text unavailable");
        var photos = new ImageAnalysisResult(List.of(), Map.of());
        when(image.analyze(any())).thenReturn(photos);
        when(text.extract(any(), any(), any(), any())).thenThrow(failure);
        assertThatThrownBy(this::run).isSameAs(failure);
        assertThat(saved).containsExactly(photos);
        verify(synthesis, never()).synthesize(any());
    }

    @Test
    void stopsTheOutstandingTextReadOnPhotoFailure() {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var failure = new IllegalStateException("Photo unavailable");
        when(text.extract(any(), any(), any(), any())).thenAnswer(call -> {
            started.countDown();
            try {
                Thread.sleep(5000);
            } catch (InterruptedException stopped) {
                interrupted.countDown();
                throw stopped;
            }
            throw new AssertionError("Text read should have been cancelled");
        });
        when(image.analyze(any())).thenAnswer(call -> {
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            throw failure;
        });
        assertThatThrownBy(this::run).isSameAs(failure);
        assertThat(interrupted.getCount()).isZero();
        assertThat(saved).isEmpty();
        verify(synthesis, never()).synthesize(any());
    }
}
