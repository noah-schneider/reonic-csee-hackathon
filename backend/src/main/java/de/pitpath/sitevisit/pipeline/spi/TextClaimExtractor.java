package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ExtraDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.TextExtractionResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import java.util.List;

public interface TextClaimExtractor {

    String strategyName();

    TextExtractionResult extract(
            Checklist checklist,
            TranscriptDocument transcript,
            List<ExtraDocument> extraDocuments,
            TraceContext traceContext
    );
}
