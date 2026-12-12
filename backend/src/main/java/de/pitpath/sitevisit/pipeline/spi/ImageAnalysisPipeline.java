package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisResult;

/**
 * Batch-level image analysis SPI: swap the entire image treatment strategy (per-photo staged vision,
 * joint multi-image batch, CV/Python sidecar, or raw pass-through) with a single Spring bean.
 */
public interface ImageAnalysisPipeline {

    String strategyName();

    /** Identifies settings that affect reuse of persisted per-photo observations. */
    default String observationVersion() {
        return strategyName();
    }

    ImageAnalysisResult analyze(ImageAnalysisContext context);
}
