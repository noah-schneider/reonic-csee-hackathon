package de.pitpath.sitevisit.storage;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ImageThumbnailService {

    private static final Logger log = LoggerFactory.getLogger(ImageThumbnailService.class);
    private static final int THUMB_MAX_DIM = 480;

    public String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public ImageMetadata inspectAndThumbnail(byte[] originalBytes) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(originalBytes));
            if (img == null) {
                return new ImageMetadata(null, null, null);
            }
            int w = img.getWidth();
            int h = img.getHeight();
            byte[] thumb = generateThumbnail(img, THUMB_MAX_DIM);
            return new ImageMetadata(w, h, thumb);
        } catch (Exception e) {
            log.debug("Could not decode image for thumbnailing: {}", e.getMessage());
            return new ImageMetadata(null, null, null);
        }
    }

    public byte[] resizeForVision(byte[] originalBytes, int maxDimension) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(originalBytes));
            if (img == null) return originalBytes;
            int max = Math.max(img.getWidth(), img.getHeight());
            if (max <= maxDimension) return originalBytes;
            return generateThumbnail(img, maxDimension);
        } catch (Exception e) {
            return originalBytes;
        }
    }

    private byte[] generateThumbnail(BufferedImage img, int maxDim) throws Exception {
        int w = img.getWidth();
        int h = img.getHeight();
        double scale = Math.min(1.0, (double) maxDim / Math.max(w, h));
        int tw = Math.max(1, (int) Math.round(w * scale));
        int th = Math.max(1, (int) Math.round(h * scale));

        BufferedImage out = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(img, 0, 0, tw, th, null);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(out, "jpg", baos);
        return baos.toByteArray();
    }

    public record ImageMetadata(Integer width, Integer height, byte[] thumbnailJpeg) {}
}
