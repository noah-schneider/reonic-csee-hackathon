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

    static Handover withExtras(Handover h, String customerName) throws Exception {
        Header head = h.header();
        Header renamed = new Header(head.title(), customerName, head.address(), head.visitDate(), head.start(), head.end(),
                head.consultant(), head.scope(), head.completionPercent(), head.openRequiredTasks());
        return new Handover(h.visitId(), renamed, h.facts(), h.risks(), h.access(), h.promises(), h.openPoints(),
                h.photos(), new FloorPlan("Ground floor, sketched on site", "image/jpeg", jpeg(800, 500)),
                List.of(new OfferInterest("Wallbox", 1200, 1800, "Asked about charging the new car")),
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
        assertThat(html).contains("Floor plan").contains("Wallbox").contains("1.200 € – 1.800 €")
                .contains("Expected funding total").contains("12.500 €");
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
                    "reported by customer", "Wallbox");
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
