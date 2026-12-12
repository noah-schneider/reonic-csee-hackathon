package de.pitpath.sitevisit.handover;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.openhtmltopdf.svgsupport.BatikSVGDrawer;
import com.openhtmltopdf.svgsupport.BatikSVGDrawer.SvgExternalResourceMode;
import com.openhtmltopdf.svgsupport.BatikSVGDrawer.SvgScriptMode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/** Renders handover XHTML to an A4 PDF with the Geist fonts embedded. */
public final class HandoverPdf {

    static final String[][] FONTS = {
            {"Geist.ttf", "400"}, {"Geist-Medium.ttf", "500"}, {"Geist-SemiBold.ttf", "600"}};

    private HandoverPdf() {}

    public static byte[] render(String xhtml, String title) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.useSVGDrawer(new BatikSVGDrawer(SvgScriptMode.SECURE, SvgExternalResourceMode.SECURE));
            for (String[] font : FONTS) {
                builder.useFont(() -> resource("/handover/fonts/" + font[0]), "Geist", Integer.parseInt(font[1]),
                        FontStyle.NORMAL, true);
            }
            builder.withHtmlContent(xhtml, null);
            builder.withProducer("Reonic site visit copilot");
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not render the handover PDF", e);
        }
    }

    static InputStream resource(String path) {
        InputStream in = HandoverPdf.class.getResourceAsStream(path);
        if (in == null) throw new IllegalStateException("Missing resource " + path);
        return in;
    }

    static byte[] bytes(String path) {
        try (InputStream in = resource(path)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
