package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;

/**
 * Targeted high-detail OCR & inspection pass (meters 1.8.0/2.8.0, nameplates, POA forms, open cabinets, tiles).
 */
public interface DetailOcrAnalyzer {

    PhotoObservation refineWithDetailPass(
            PhotoInput photo,
            PhotoObservation initialObservation,
            String focusedReason,
            TraceContext traceContext
    );
}
