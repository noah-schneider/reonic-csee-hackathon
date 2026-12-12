package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PixelStats;
import de.pitpath.sitevisit.pipeline.spi.PhotoPreProcessor;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.*;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deterministic image pre-processor: computes Laplacian sharpness, mean luminance,
 * and 64-bit difference hash (dHash) to spot exact or near-duplicate shots before calling a VLM.
 */
@Component
public class DefaultPhotoPreProcessor implements PhotoPreProcessor {

    private static final Logger log = LoggerFactory.getLogger(DefaultPhotoPreProcessor.class);
    private static final double BLUR_SHARPNESS_THRESHOLD = 45.0;
    private static final double DARK_BRIGHTNESS_THRESHOLD = 42.0;
    private static final int DUPLICATE_HAMMING_THRESHOLD = 4;

    @Override
    public Map<String, PixelStats> preProcess(List<PhotoInput> photos) {
        Map<String, PixelStats> statsByFile = new LinkedHashMap<>();
        Map<String, Long> seenHashes = new LinkedHashMap<>();
        Map<String, String> seenSha = new LinkedHashMap<>();

        for (PhotoInput photo : photos) {
            if (photo.existingObservation() == null) continue;
            rememberOriginal(seenSha, photo);
            PixelStats stored = photo.existingObservation().pixelStats();
            if (stored != null && stored.dHashHex() != null) {
                seenHashes.put(photo.filename(), Long.parseUnsignedLong(stored.dHashHex(), 16));
                statsByFile.put(photo.filename(), stored);
            }
        }

        for (PhotoInput photo : photos) {
            if (photo.existingObservation() != null) continue;
            try {
                byte[] bytes = photo.bytesLoader().get();
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                if (img == null) continue;

                int w = img.getWidth();
                int h = img.getHeight();
                double[] metrics = computeSharpnessAndBrightness(img);
                long dHash = computeDHash(img);
                String hashHex = String.format("%016x", dHash);

                String dupOf = seenSha.get(photo.sha256());
                boolean exactDuplicate = dupOf != null;
                if (!exactDuplicate) {
                    for (Map.Entry<String, Long> prev : seenHashes.entrySet()) {
                        if (Long.bitCount(prev.getValue() ^ dHash) <= DUPLICATE_HAMMING_THRESHOLD) {
                            dupOf = prev.getKey();
                            break;
                        }
                    }
                }
                rememberOriginal(seenSha, photo);
                seenHashes.put(photo.filename(), dHash);

                PixelStats stats = new PixelStats(
                        w,
                        h,
                        Math.round(metrics[0] * 10.0) / 10.0,
                        Math.round(metrics[1] * 10.0) / 10.0,
                        hashHex,
                        metrics[0] < BLUR_SHARPNESS_THRESHOLD,
                        metrics[1] < DARK_BRIGHTNESS_THRESHOLD,
                        dupOf,
                        exactDuplicate
                );
                statsByFile.put(photo.filename(), stats);
            } catch (Exception e) {
                log.debug("Pre-processing skipped for {}: {}", photo.filename(), e.getMessage());
            }
        }
        return statsByFile;
    }

    private static void rememberOriginal(Map<String, String> seen, PhotoInput photo) {
        if (photo.sha256() != null && !photo.sha256().isBlank()) {
            seen.putIfAbsent(photo.sha256(), photo.filename());
        }
    }

    private double[] computeSharpnessAndBrightness(BufferedImage original) {
        int targetW = Math.min(320, original.getWidth());
        int targetH = Math.max(1, (int) Math.round(original.getHeight() * ((double) targetW / original.getWidth())));
        BufferedImage small = resizeGray(original, targetW, targetH);

        int[][] gray = new int[targetH][targetW];
        for (int y = 0; y < targetH; y++) {
            for (int x = 0; x < targetW; x++) {
                gray[y][x] = small.getRGB(x, y) & 0xFF;
            }
        }
        double meanBright = meanLuma(original, targetW, targetH);

        double sumLap = 0;
        double sumLapSq = 0;
        int count = 0;
        for (int y = 1; y < targetH - 1; y++) {
            for (int x = 1; x < targetW - 1; x++) {
                double lap = -4.0 * gray[y][x]
                        + gray[y - 1][x] + gray[y + 1][x]
                        + gray[y][x - 1] + gray[y][x + 1];
                sumLap += lap;
                sumLapSq += lap * lap;
                count++;
            }
        }
        double variance = 0;
        if (count > 0) {
            double mean = sumLap / count;
            variance = Math.max(0.0, (sumLapSq / count) - (mean * mean));
        }
        return new double[]{variance, meanBright};
    }

    /**
     * Mean sRGB luma (0..255). Drawing into TYPE_BYTE_GRAY goes through a linear grey colour space and
     * lifts dark pixels (an image with luma 9 reads as ~51), so brightness is measured on RGB instead.
     */
    private static double meanLuma(BufferedImage original, int w, int h) {
        BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(original, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        double sum = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = rgb.getRGB(x, y);
                sum += 0.299 * ((p >> 16) & 0xFF) + 0.587 * ((p >> 8) & 0xFF) + 0.114 * (p & 0xFF);
            }
        }
        return sum / (w * (double) h);
    }

    private long computeDHash(BufferedImage original) {
        BufferedImage tiny = resizeGray(original, 9, 8);
        long hash = 0L;
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int left = tiny.getRGB(x, y) & 0xFF;
                int right = tiny.getRGB(x + 1, y) & 0xFF;
                hash = (hash << 1) | (left > right ? 1L : 0L);
            }
        }
        return hash;
    }

    private BufferedImage resizeGray(BufferedImage src, int w, int h) {
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return dst;
    }
}
