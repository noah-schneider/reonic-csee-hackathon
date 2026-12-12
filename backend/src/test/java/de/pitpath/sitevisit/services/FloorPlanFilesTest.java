package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class FloorPlanFilesTest {

    public static byte[] raster(String format, int width, int height) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out);
        return out.toByteArray();
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void identifiesFormatsByTheirBytes() throws Exception {
        assertThat(FloorPlanFiles.inspect(raster("png", 40, 30)))
                .isEqualTo(new FloorPlanFiles.Inspected("image/png", 40, 30));
        assertThat(FloorPlanFiles.inspect(raster("jpg", 20, 10)))
                .isEqualTo(new FloorPlanFiles.Inspected("image/jpeg", 20, 10));
        assertThat(FloorPlanFiles.inspect(utf8("""
                ﻿<?xml version="1.0"?>
                <svg xmlns="http://www.w3.org/2000/svg" width="800px" height="600"><rect width="10" height="10"/></svg>
                """))).isEqualTo(new FloorPlanFiles.Inspected("image/svg+xml", 800, 600));
    }

    @Test
    void readsTheSvgSizeFromTheViewBoxWhenWidthIsRelative() {
        var svg = FloorPlanFiles.inspect(utf8("""
                <svg xmlns="http://www.w3.org/2000/svg" width="100%" viewBox="0 0 1200.4 900"/>"""));
        assertThat(svg.width()).isEqualTo(1200);
        assertThat(svg.height()).isEqualTo(900);
        var unknown = FloorPlanFiles.inspect(utf8("<svg xmlns=\"http://www.w3.org/2000/svg\"/>"));
        assertThat(unknown.width()).isNull();
    }

    @Test
    void rejectsScriptsDoctypesAndOtherFiles() {
        String[] unsafe = {
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:x=\"http://www.w3.org/1999/xlink\">"
                        + "<a x:href=\"javascript:alert(1)\"><rect/></a></svg>",
        };
        for (String svg : unsafe) {
            assertThatThrownBy(() -> FloorPlanFiles.inspect(utf8(svg)))
                    .isInstanceOf(BadRequestException.class).hasMessageContaining("scripts");
        }
        assertThatThrownBy(() -> FloorPlanFiles.inspect(utf8("""
                <?xml version="1.0"?><!DOCTYPE svg [<!ENTITY x SYSTEM "file:///etc/passwd">]>
                <svg xmlns="http://www.w3.org/2000/svg"><text>&x;</text></svg>""")))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("DOCTYPE");
        assertThatThrownBy(() -> FloorPlanFiles.inspect(utf8("<html><body/></html>")))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("SVG, PNG or JPEG");
        assertThatThrownBy(() -> FloorPlanFiles.inspect(utf8("%PDF-1.7")))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("SVG, PNG or JPEG");
        assertThatThrownBy(() -> FloorPlanFiles.inspect(new byte[0]))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("empty");
        assertThatThrownBy(() -> FloorPlanFiles.inspect(new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2}))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Could not read");
    }

    @Test
    void enforcesTheSizeLimits() throws Exception {
        byte[] large = new byte[(int) FloorPlanFiles.MAX_BYTES + 1];
        large[0] = '<';
        assertThatThrownBy(() -> FloorPlanFiles.inspect(large)).hasMessageContaining("15 MB");
        byte[] wide = raster("png", FloorPlanFiles.MAX_RASTER_SIDE + 1, 1);
        assertThatThrownBy(() -> FloorPlanFiles.inspect(wide)).hasMessageContaining("8192 pixels");
    }

    @Test
    void namesUnnamedUploadsAndRejectsPaths() {
        assertThat(FloorPlanService.filename(null, "image/svg+xml")).isEqualTo("floor-plan.svg");
        assertThat(FloorPlanService.filename(" ", "image/jpeg")).isEqualTo("floor-plan.jpg");
        assertThat(FloorPlanService.filename("Ground floor.png", "image/png")).isEqualTo("Ground floor.png");
        assertThatThrownBy(() -> FloorPlanService.filename("../plan.svg", "image/svg+xml"))
                .isInstanceOf(BadRequestException.class);
    }
}
