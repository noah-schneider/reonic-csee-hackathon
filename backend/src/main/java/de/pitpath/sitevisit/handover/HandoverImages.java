package de.pitpath.sitevisit.handover;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Crops key photos to 3:2 and scales them down so the summary loads fast and the PDF stays small. */
public final class HandoverImages {

    static final int WIDTH = 960;
    static final int HEIGHT = 640;

    private HandoverImages() {}

    /** Returns a 3:2 JPEG, or null when the bytes are not a readable image. */
    public static byte[] keyPhoto(byte[] original) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(original));
            if (img == null) return null;
            double target = (double) WIDTH / HEIGHT;
            int w = img.getWidth();
            int h = img.getHeight();
            int cw = w;
            int ch = (int) Math.round(w / target);
            if (ch > h) {
                ch = h;
                cw = (int) Math.round(h * target);
            }
            int x = (w - cw) / 2;
            int y = (h - ch) / 2;
            int ow = Math.min(WIDTH, cw);
            int oh = (int) Math.round(ow / target);
            BufferedImage out = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(img, 0, 0, ow, oh, x, y, x + cw, y + ch, null);
            } finally {
                g.dispose();
            }
            return jpeg(out, 0.82f);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static byte[] jpeg(BufferedImage image, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(stream);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    public static String dataUri(String contentType, byte[] bytes) {
        return "data:" + contentType + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }
}
