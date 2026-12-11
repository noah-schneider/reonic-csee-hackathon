package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

class DefaultPhotoPreProcessorTest {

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
        var observed = new PhotoObservation("sharp.png", "a", true, false, null, List.of(), "meter",
                List.of(), "", List.of(), List.of(), List.of(), false, 1, stats.get("sharp.png"));
        var saved = new PhotoInput(null, "sharp.png", "image/png", "a", () -> fail("Stored bytes should not be read"), observed);
        var incremental = processor.preProcess(List.of(photo("copy.png", "a", sharp), saved));
        assertThat(incremental.get("copy.png").likelyDuplicateOf()).isEqualTo("sharp.png");
    }

    private PhotoInput photo(String name, String sha, BufferedImage image) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return new PhotoInput(null, name, "image/png", sha, bytes::toByteArray, null);
    }
}
