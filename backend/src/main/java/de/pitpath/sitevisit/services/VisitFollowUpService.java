package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.Trade;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.repositories.VisitSourceRepository;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.FollowUpDraft;
import de.pitpath.sitevisit.pipeline.spi.FollowUpGenerator;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.requests.FollowUpRequest;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VisitFollowUpService {
    private final VisitRepository visits;
    private final VisitSourceRepository sources;
    private final ChecklistTemplateService templates;
    private final VisitJson json;
    private final ChecklistEngine engine;
    private final WhatsAppQuestions whatsAppQuestions;
    private final PipelineTracer tracer;
    private final FollowUpGenerator followUp;

    WhatsAppQuestions.Options options(VisitEntity visit, Checklist checklist, FilledChecklist filled) {
        // Limit the draft to the work ordered, without altering the stored checklist or its decisions.
        String scope = visit.getDetails() == null ? null : visit.getDetails().scope();
        Trade requested = Trade.from(scope);
        if (requested != null) {
            var items = new LinkedHashMap<>(filled.items());
            for (var index : engine.indexAllItems(checklist)) {
                if (!index.item().isFillable()) continue;
                Trade trade = Trade.of(checklist.blocks().get(index.blockIndex()));
                if (trade == null) trade = Trade.from(index.segmentName());
                var answer = items.get(index.item().id());
                if (trade != null && trade != requested && (answer == null || answer.status() != FillStatus.FILLED)) {
                    items.put(index.item().id(), new FilledItem(null,
                            FillStatus.NOT_APPLICABLE, null, null, null));
                }
            }
            filled = new FilledChecklist(items, filled.flags());
        }
        var transcript = sources.findByVisitIdAndSourceTypeOrderByCreatedAtAsc(visit.getId(), SourceType.TRANSCRIPT).stream()
                .filter(source -> source.getRawContentJson() != null)
                .map(source -> json.read(source.getRawContentJson(), TranscriptDocument.class))
                .filter(Objects::nonNull)
                .flatMap(document -> document.safeSegments().stream())
                .map(TranscriptSegment::text).toList();
        return whatsAppQuestions.available(checklist, filled, transcript);
    }

    public FollowUpDraft followUp(UUID id, FollowUpRequest request) {
        VisitEntity visit = visits.require(id);
        Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
        FilledChecklist filled = json.filled(visit.getFilledChecklistJson());
        List<WhatsAppQuestions.Question> questions = null;
        if ("whatsapp".equals(request.channel())) {
            questions = options(visit, checklist, filled)
                    .select(request.itemIds(), request.requestVisitTime());
        } else if (request.requestVisitTime()) {
            throw new BadRequestException("Visit time requests are available for WhatsApp only");
        }
        String language = request.language() == null || request.language().isBlank() ? "en" : request.language();
        TraceContext trace = tracer.startTrace("site-visit-follow-up", id.toString(), List.of("visit", "follow-up"),
                Map.of("language", language, "completion", engine.computeStats(checklist, filled)), Map.of());
        try {
            FollowUpDraft draft = followUp.generate(checklist, filled, request.recipient(), visit.getCustomerName(), language, questions, trace);
            tracer.finishTrace(trace, Map.of("missingItems", draft.missingItems().size()), Map.of());
            return draft;
        } catch (RuntimeException e) {
            tracer.finishTrace(trace, Map.of("error", e.getClass().getSimpleName()), Map.of());
            throw e;
        }
    }
}
