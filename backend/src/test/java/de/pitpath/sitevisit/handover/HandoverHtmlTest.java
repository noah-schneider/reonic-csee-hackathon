package de.pitpath.sitevisit.handover;

import static org.assertj.core.api.Assertions.assertThat;

import de.pitpath.sitevisit.handover.HandoverModels.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;

class HandoverHtmlTest {

    static String web(Handover h) {
        return HandoverHtml.render(h, new HandoverHtml.Mode(false, "/handover/t.pdf", "/handover/assets",
                "/handover/assets/reonic-wordmark.svg", p -> "/handover/t/photos/" + p.photoId(), f -> "data:,"));
    }

    static String pdfMarkup(Handover h, String photo) {
        return HandoverHtml.render(h, new HandoverHtml.Mode(true, null, null,
                HandoverImages.dataUri("image/png", HandoverPdf.bytes("/handover/reonic-wordmark.png")),
                p -> photo, f -> HandoverImages.dataUri(f.contentType(), f.image())));
    }

    static byte[] jpeg(int w, int h) throws Exception {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(new Color(180, 90, 60));
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    static final String SVG = """
            <svg xmlns="http://www.w3.org/2000/svg" width="400" height="300" viewBox="0 0 400 300">
              <rect x="10" y="10" width="380" height="280" fill="none" stroke="#071b71" stroke-width="4"/>
              <text x="40" y="60" font-size="20">Kitchen</text>
            </svg>
            """;

    static Handover withExtras(Handover h, String customerName) throws Exception {
        Header head = h.header();
        Header renamed = new Header(head.title(), customerName, head.address(), head.visitDate(), head.start(), head.end(),
                head.consultant(), head.scope(), head.completionPercent(), head.openRequiredTasks());
        return new Handover(h.visitId(), renamed, h.facts(), h.risks(), h.access(), h.promises(), h.openPoints(),
                h.photos(), List.of(new FloorPlan("Ground floor, sketched on site", "image/jpeg", jpeg(800, 500)),
                        new FloorPlan("plan.svg", "image/svg+xml", SVG.getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                List.of(new OfferInterest("Wallbox", 1200, 1800, null, null, "Asked about charging the new car"),
                        new OfferInterest("Energy management (HEMS)", 500, 1500, 3, 8, null)),
                new FundingTotal(12500, null), h.paperwork(), h.generatedAt());
    }

    @Test
    void webPageIsWellFormedAndEscapesVisitText() throws Exception {
        Handover h = withExtras(HandoverAssemblerTest.pvHandover(), "Müller <script>alert(1)</script> & Söhne");
        String html = web(h);
        assertThat(html).doesNotContain("<script>").contains("&lt;script&gt;").contains("Müller")
                .contains("Download PDF").contains("reported by customer");
        // openhtmltopdf parses XML: the markup must be well-formed.
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new java.io.StringReader(html.replace("<!DOCTYPE html>", ""))));
    }

    @Test
    void optionalSectionsRenderWhenProvided() throws Exception {
        String html = web(withExtras(HandoverAssemblerTest.pvHandover(), "Jürgen Müller"));
        String text = html.replaceAll("<[^>]+>", "");
        assertThat(text).contains("Floor plans").contains("plan.svg").contains("Wallbox").contains("1.200 € – 1.800 €")
                .contains("500 € – 1.500 € + 3 € – 8 € per month")
                .contains("Rough total").contains("1.700 € – 3.300 € + 3 € – 8 € per month")
                .contains("Expected funding total").contains("12.500 €");
        // A range never wraps in the middle, and the price column is not the one phones hide.
        assertThat(html).contains("<td class=\"price\"><span class=\"nw\">500 € – 1.500 €</span> <span class=\"nw\">+ 3 € – 8 € per month</span></td>");
    }

    @Test
    void rendersAnA4PdfWithEmbeddedFontsAndReadableGermanText() throws Exception {
        Handover h = withExtras(HandoverAssemblerTest.pvHandover(), "Jürgen Müller");
        String photo = HandoverImages.dataUri("image/jpeg", HandoverImages.keyPhoto(jpeg(1536, 1024)));
        byte[] pdf = HandoverPdf.render(pdfMarkup(h, photo), "Handover");
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(doc.getNumberOfPages()).isBetween(2, 5);
            assertThat(doc.getPage(0).getMediaBox().getWidth()).isCloseTo(595f, org.assertj.core.data.Offset.offset(2f));
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("Jürgen Müller", "Lindenstraße 4, 80331 München", "Risks and conflicts",
                    "Key facts", "Open points", "Grid operator registration", "Marktstammdatenregister",
                    "reported by customer", "Wallbox", "Rough total", "Floor plans");
            for (var page : doc.getPages()) {
                for (var name : page.getResources().getFontNames()) {
                    PDFont font = page.getResources().getFont(name);
                    assertThat(font.getName()).contains("Geist");
                    assertThat(font.isEmbedded()).isTrue();
                }
            }
        }
    }

    @Test
    void keyPhotosAreCroppedToThreeByTwo() throws Exception {
        byte[] cropped = HandoverImages.keyPhoto(jpeg(1024, 1536));
        BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(cropped));
        assertThat(image.getWidth() * 2).isEqualTo(image.getHeight() * 3);
        assertThat(HandoverImages.keyPhoto("not an image".getBytes())).isNull();
    }
}
