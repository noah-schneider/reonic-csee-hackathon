package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.spi.DetailOcrAnalyzer;
import de.pitpath.sitevisit.services.VisitJson;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultPhotoPreProcessorTest {

    @Test
    void olderObservationsRemainReadableButAreNotReusedAcrossModelSettings() {
        var json = new VisitJson(new ObjectMapper());
        var observation = new PhotoObservation("file.jpg", "digest", true, null, false, null,
                List.of(), "room", List.of(), "Overview", List.of(), List.of(), List.of(), false, .9, null);
        var stored = json.writeObservation(observation, "model-a:low");
        assertThat(json.read(stored, PhotoObservation.class)).isEqualTo(observation);
        assertThat(json.reusableObservation(stored, "model-a:low")).isEqualTo(observation);
        assertThat(json.reusableObservation(stored, "model-a:high")).isNull();
        assertThat(json.reusableObservation(stored, "model-b:low")).isNull();
        assertThat(json.reusableObservation(json.write(observation), "model-a:low")).isNull();
    }

    @Test
    void spotsBlurDarknessAndAnExactDuplicate() throws Exception {
        var sharp = new BufferedImage(80, 80, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 80; y++) {
            for (int x = 0; x < 80; x++) sharp.setRGB(x, y, (x + y) % 2 == 0 ? Color.WHITE.getRGB() : Color.BLACK.getRGB());
        }
        var flat = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        var graphics = flat.createGraphics();
        graphics.setColor(Color.GRAY);
        graphics.fillRect(0, 0, 60, 60);
        graphics.dispose();
        var dark = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        var processor = new DefaultPhotoPreProcessor();
        var first = photo("sharp.png", "a", sharp);
        var stats = processor.preProcess(List.of(first, photo("flat.png", "b", flat),
                photo("dark.png", "c", dark), photo("copy.png", "a", sharp)));

        assertThat(stats.get("sharp.png").likelyBlurry()).isFalse();
        assertThat(stats.get("flat.png").likelyBlurry()).isTrue();
        assertThat(stats.get("flat.png").likelyDark()).isFalse();
        assertThat(stats.get("dark.png").likelyDark()).isTrue();
        assertThat(stats.get("copy.png").likelyDuplicateOf()).isEqualTo("sharp.png");
        assertThat(stats.get("copy.png").exactDuplicate()).isTrue();
        var observed = new PhotoObservation("sharp.png", "a", true, null, false, null, List.of(), "meter",
                List.of(), "", List.of(), List.of(), List.of(), false, 1, stats.get("sharp.png"));
        var saved = new PhotoInput(null, "sharp.png", "image/png", "a", () -> fail("Stored bytes should not be read"), observed);
        var incremental = processor.preProcess(List.of(photo("copy.png", "a", sharp), saved));
        assertThat(incremental.get("copy.png").likelyDuplicateOf()).isEqualTo("sharp.png");
        assertThat(incremental.get("copy.png").exactDuplicate()).isTrue();
    }

    @Test
    void aDimPhotoWithSomeDetailIsStillDark() throws Exception {
        var dim = new BufferedImage(300, 400, BufferedImage.TYPE_INT_RGB);
        var graphics = dim.createGraphics();
        graphics.setColor(new Color(6, 6, 6));
        graphics.fillRect(0, 0, 300, 400);
        graphics.setColor(new Color(14, 14, 14));
        graphics.fillRect(50, 80, 200, 230);
        graphics.setColor(new Color(30, 30, 30));
        graphics.drawString("1.8.0 012345,6", 70, 170);
        graphics.dispose();
        var dusk = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        graphics = dusk.createGraphics();
        graphics.setColor(new Color(70, 70, 70));
        graphics.fillRect(0, 0, 60, 60);
        graphics.dispose();

        var stats = new DefaultPhotoPreProcessor().preProcess(List.of(photo("dim.png", "d", dim), photo("dusk.png", "e", dusk)));

        assertThat(stats.get("dim.png").meanBrightness()).isLessThan(15);
        assertThat(stats.get("dim.png").likelyDark()).isTrue();
        assertThat(stats.get("dusk.png").meanBrightness()).isBetween(69.0, 71.0);
        assertThat(stats.get("dusk.png").likelyDark()).isFalse();
    }

    @Test
    void aSmallDisplayChangeSurvivesAPerceptualHashCollision() throws Exception {
        var screen = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        var first = photo("first.png", "a", screen);
        screen.setRGB(1, 1, Color.WHITE.getRGB());
        var second = photo("second.png", "b", screen);
        var stats = new DefaultPhotoPreProcessor().preProcess(List.of(first, second));
        assertThat(stats.get("first.png").dHashHex()).isEqualTo(stats.get("second.png").dHashHex());
        assertThat(stats.get("second.png").likelyDuplicateOf()).isEqualTo("first.png");
        assertThat(stats.get("second.png").exactDuplicate()).isFalse();
    }

    @Test
    void detailPassReadsBothDisplaysButSkipsTheByteForByteCopy() throws Exception {
        var client = mock(OpenAiClient.class);
        when(client.visionJson(any(), any(), any(), anyList(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new ObjectMapper().readTree("""
                        {"subject_category":"electricity_meter","usable":true,"needs_detail_ocr":true}
                        """));
        var triage = new OpenAiPhotoTriageAnalyzer(client, new OpenAiProperties(null, null, null, null, null,
                null, null, 0, 0, null, null, true, null, null), mock(AiResponseCache.class), new ChecklistEngine(), new ImageThumbnailService());
        var detail = mock(DetailOcrAnalyzer.class);
        when(detail.refineWithDetailPass(any(), any(), any(), any())).thenAnswer(call -> call.getArgument(1));
        var pipeline = new StagedImageAnalysisPipeline(new DefaultPhotoPreProcessor(), triage, detail,
                new PipelineProperties(null, null, null, null, 2, 1, true, true, false, 1), mock(PipelineTracer.class), mock(OpenAiProperties.class));
        var screen = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        var first = photo("first.png", "a", screen);
        screen.setRGB(1, 1, Color.WHITE.getRGB());
        var second = photo("second.png", "b", screen);
        var copy = photo("copy.png", "b", screen);
        var result = pipeline.analyze(new ImageAnalysisContext(new Checklist("Visit", "site", List.of()),
                List.of(first, second, copy), false, TraceContext.noop(), null));
        assertThat(result.observations()).extracting(PhotoObservation::duplicateOf).containsExactly(null, null, "second.png");
        verify(detail).refineWithDetailPass(eq(first), any(), any(), any());
        verify(detail).refineWithDetailPass(eq(second), any(), any(), any());
        verifyNoMoreInteractions(detail);
    }

    @Test
    void missingChecksumsCannotProveTwoImagesAreIdentical() throws Exception {
        var screen = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        var stats = new DefaultPhotoPreProcessor().preProcess(List.of(
                photo("first.png", null, screen), photo("second.png", null, screen)));
        assertThat(stats.get("second.png").exactDuplicate()).isFalse();
    }

    private PhotoInput photo(String name, String sha, BufferedImage image) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return new PhotoInput(null, name, "image/png", sha, bytes::toByteArray, null);
    }
}
