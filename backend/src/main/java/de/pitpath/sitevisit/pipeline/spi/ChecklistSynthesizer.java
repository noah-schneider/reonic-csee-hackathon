package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.SynthesisContext;
import java.util.List;

public interface ChecklistSynthesizer {

    String strategyName();

    FilledChecklist synthesize(SynthesisContext context);

    FilledItem repairItem(
            ChecklistItem item,
            FilledItem invalidItem,
            List<String> validationErrors,
            SynthesisContext context,
            TraceContext traceContext
    );
}
