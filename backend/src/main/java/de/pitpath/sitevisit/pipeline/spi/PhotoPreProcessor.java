package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PixelStats;
import java.util.List;
import java.util.Map;

/**
 * Deterministic pre-processing SPI (blur/sharpness, brightness, perceptual hash duplicate detection).
 */
public interface PhotoPreProcessor {

    Map<String, PixelStats> preProcess(List<PhotoInput> photos);
}
