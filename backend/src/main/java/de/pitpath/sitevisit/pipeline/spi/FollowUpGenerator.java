package de.pitpath.sitevisit.pipeline.spi;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.services.WhatsAppQuestions;
import de.pitpath.sitevisit.pipeline.PipelineModels.FollowUpDraft;

public interface FollowUpGenerator {

    FollowUpDraft generate(
            Checklist checklist,
            FilledChecklist filledChecklist,
            String recipient,
            String customerName,
            String language,
            java.util.List<WhatsAppQuestions.Question> questions,
            TraceContext traceContext
    );
}
