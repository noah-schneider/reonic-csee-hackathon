package de.pitpath.sitevisit.upsell;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.services.ChecklistTemplateService;
import de.pitpath.sitevisit.services.VisitJson;
import de.pitpath.sitevisit.upsell.UpsellEngine.PhotoFinding;
import de.pitpath.sitevisit.upsell.UpsellEngine.Suggestion;
import de.pitpath.sitevisit.upsell.UpsellEngine.VisitInput;
import de.pitpath.sitevisit.upsell.UpsellResponse.Localized;
import de.pitpath.sitevisit.upsell.UpsellResponse.MonthlyLine;
import de.pitpath.sitevisit.upsell.UpsellResponse.Range;
import de.pitpath.sitevisit.upsell.UpsellRules.Offer;
import de.pitpath.sitevisit.upsell.UpsellRules.Text;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Additional offers for the consultant. Suggestions are recomputed from the visit's current checklist (latest
 * pipeline run plus operator edits) and photo findings on every read, so they follow each run without a separate
 * job. Only the consultant's decisions are stored.
 */
@Service
public class UpsellService {

    private final UpsellEngine engine;
    private final VisitRepository visits;
    private final VisitPhotoRepository photos;
    private final VisitUpsellRepository decisions;
    private final ChecklistTemplateService templates;
    private final VisitJson json;

    public UpsellService(ObjectMapper mapper, ChecklistEngine checklistEngine, VisitRepository visits,
                         VisitPhotoRepository photos, VisitUpsellRepository decisions,
                         ChecklistTemplateService templates, VisitJson json) {
        this.engine = new UpsellEngine(UpsellRules.load(mapper), checklistEngine);
        this.visits = visits;
        this.photos = photos;
        this.decisions = decisions;
        this.templates = templates;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public UpsellResponse get(UUID visitId) {
        return response(visits.findById(visitId).orElseThrow(() -> new ResourceNotFoundException("Visit not found")));
    }

    @Transactional
    public UpsellResponse update(UUID visitId, UpsellUpdateRequest request) {
        VisitEntity visit = visits.findForUpdate(visitId).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
        if (engine.rules().offer(request.offerId()) == null) throw new BadRequestException("Unknown offer " + request.offerId());
        VisitUpsellEntity decision = decisions.findByVisitIdAndOfferId(visitId, request.offerId()).orElseGet(() -> {
            var created = new VisitUpsellEntity();
            created.setVisitId(visitId);
            created.setOfferId(request.offerId());
            return created;
        });
        if (request.mentioned() != null) decision.setMentioned(request.mentioned());
        if (request.interested() != null) decision.setInterested("unset".equals(request.interested()) ? null : request.interested());
        if (request.dismissed() != null) decision.setDismissed(request.dismissed());
        decisions.saveAndFlush(decision);
        return response(visit);
    }

    private UpsellResponse response(VisitEntity visit) {
        Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
        FilledChecklist fill = json.filled(visit.getFilledChecklistJson());
        String scope = visit.getDetails() == null ? null : visit.getDetails().scope();
        int year = (visit.getVisitDate() == null ? LocalDate.now() : visit.getVisitDate()).getYear();
        List<Suggestion> suggestions = engine.evaluate(new VisitInput(scope, year, checklist, fill, photoFindings(visit.getId())));
        Map<String, VisitUpsellEntity> stored = decisions.findByVisitId(visit.getId()).stream()
                .collect(Collectors.toMap(VisitUpsellEntity::getOfferId, Function.identity()));

        List<UpsellResponse.Offer> offers = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        for (Suggestion suggestion : suggestions) {
            offers.add(offer(suggestion.offer(), suggestion.reason(), suggestion.evidence(), suggestion.strength(), true,
                    stored.get(suggestion.offer().id())));
            listed.add(suggestion.offer().id());
        }
        // Keep decisions the checklist no longer supports, e.g. an offer the customer asked about without evidence.
        for (Offer offer : engine.rules().offers()) {
            VisitUpsellEntity decision = stored.get(offer.id());
            if (listed.contains(offer.id()) || decision == null || decision.isDismissed()
                    || (!decision.isMentioned() && decision.getInterested() == null)) continue;
            offers.add(offer(offer, new Text("Added during the visit", "Während des Termins ergänzt"), List.of(), 0, false, decision));
        }

        UpsellRules rules = engine.rules();
        return new UpsellResponse(rules.asOf(), rules.placeholder(), rules.currency(), localized(rules.priceNote()),
                offers, summary(offers));
    }

    private UpsellResponse.Offer offer(Offer offer, Text reason, List<de.pitpath.sitevisit.checklist.ChecklistModels.Evidence> evidence,
                                      int strength, boolean suggested, VisitUpsellEntity decision) {
        var price = offer.price();
        return new UpsellResponse.Offer(offer.id(), localized(offer.name()), localized(offer.description()), localized(reason),
                evidence, strength, offer.service(), suggested,
                price.oneOff() == null ? null : new Range(price.oneOffLow(), price.oneOffHigh()),
                price.monthly() == null ? null : new Range(price.monthlyLow(), price.monthlyHigh()),
                localized(price.suffix()),
                decision != null && decision.isMentioned(),
                decision == null ? null : decision.getInterested(),
                decision != null && decision.isDismissed());
    }

    static UpsellResponse.Summary summary(List<UpsellResponse.Offer> offers) {
        List<UpsellResponse.Offer> interested = offers.stream()
                .filter(offer -> "yes".equals(offer.interested()) && !offer.dismissed()).toList();
        int low = 0;
        int high = 0;
        List<MonthlyLine> monthly = new ArrayList<>();
        for (UpsellResponse.Offer offer : interested) {
            if (offer.oneOff() != null) {
                low += offer.oneOff().low();
                high += offer.oneOff().high();
            }
            if (offer.monthly() != null) monthly.add(new MonthlyLine(offer.id(), offer.name(), offer.monthly()));
        }
        Range oneOff = new Range(low, high);
        return new UpsellResponse.Summary(interested.size(), oneOff, monthly, UpsellSummaryText.build(interested, oneOff));
    }

    private List<PhotoFinding> photoFindings(UUID visitId) {
        List<PhotoFinding> findings = new ArrayList<>();
        for (VisitPhotoEntity photo : photos.findByVisitIdOrderByFilenameAsc(visitId)) {
            PhotoFinding finding = photoFinding(photo.getFilename(), json.read(photo.getObservationJson(), PhotoObservation.class));
            if (finding != null) findings.add(finding);
        }
        return findings;
    }

    /** The photo analysis as one searchable text, or null for distractors, duplicates and unanalysed photos. */
    static PhotoFinding photoFinding(String filename, PhotoObservation observation) {
        if (observation == null || observation.distractor() || observation.duplicateOf() != null) return null;
        List<String> parts = new ArrayList<>();
        if (observation.summary() != null) parts.add(observation.summary());
        if (observation.visualFacts() != null) parts.addAll(observation.visualFacts());
        if (observation.hazards() != null) parts.addAll(observation.hazards());
        return parts.isEmpty() ? null : new PhotoFinding(filename, String.join(". ", parts));
    }

    private static Localized localized(Text text) {
        return text == null ? null : new Localized(text.en(), text.de());
    }
}
