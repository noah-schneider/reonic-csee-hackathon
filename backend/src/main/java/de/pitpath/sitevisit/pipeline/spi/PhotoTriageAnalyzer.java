package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.PixelStats;

public interface PhotoTriageAnalyzer {

    PhotoObservation analyzePhoto(
            Checklist checklist,
            PhotoInput photo,
            PixelStats pixelStats,
            TraceContext traceContext
    );
}
