package de.pitpath.sitevisit.handover;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.handover.HandoverModels.FloorPlan;
import de.pitpath.sitevisit.handover.HandoverModels.Handover;
import de.pitpath.sitevisit.handover.HandoverModels.KeyPhoto;
import de.pitpath.sitevisit.handover.HandoverSources.FloorPlanSource;
import de.pitpath.sitevisit.handover.HandoverSources.FundingTotalSource;
import de.pitpath.sitevisit.handover.HandoverSources.OfferInterestSource;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.TextExtractionResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import de.pitpath.sitevisit.repositories.ItemOverrideRepository;
import de.pitpath.sitevisit.repositories.PipelineRunRepository;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitSourceRepository;
import de.pitpath.sitevisit.services.ChecklistTemplateService;
import de.pitpath.sitevisit.services.VisitJson;
import de.pitpath.sitevisit.services.VisitService;
import de.pitpath.sitevisit.storage.ContentStorageService;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Builds the planner handover and manages its share links. Nothing is sent anywhere. */
@Service
public class HandoverService {

    private static final Logger log = LoggerFactory.getLogger(HandoverService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final VisitService visits;
    private final ChecklistTemplateService templates;
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final PipelineRunRepository runs;
    private final ItemOverrideRepository overrides;
    private final HandoverShareRepository shares;
    private final ContentStorageService storage;
    private final VisitJson json;
    private final HandoverAssembler assembler;
    private final ObjectProvider<FloorPlanSource> floorPlans;
    private final ObjectProvider<OfferInterestSource> offers;
    private final ObjectProvider<FundingTotalSource> funding;
    private final Clock clock;

    public HandoverService(VisitService visits, ChecklistTemplateService templates, VisitPhotoRepository photos,
                           VisitSourceRepository sources, PipelineRunRepository runs, ItemOverrideRepository overrides,
                           HandoverShareRepository shares,
                           ContentStorageService storage, VisitJson json, ChecklistEngine engine, ObjectMapper mapper,
                           ObjectProvider<FloorPlanSource> floorPlans, ObjectProvider<OfferInterestSource> offers,
                           ObjectProvider<FundingTotalSource> funding) {
        this.visits = visits;
        this.templates = templates;
        this.photos = photos;
        this.sources = sources;
        this.runs = runs;
        this.overrides = overrides;
        this.shares = shares;
        this.storage = storage;
        this.json = json;
        this.assembler = new HandoverAssembler(engine, PaperworkRules.load(mapper));
        this.floorPlans = floorPlans;
        this.offers = offers;
        this.funding = funding;
        this.clock = Clock.systemUTC();
    }

    // ---- content ----

    @Transactional(readOnly = true)
    public Handover handover(UUID visitId) {
        return assembler.assemble(input(visitId));
    }

    HandoverInput input(UUID visitId) {
        VisitEntity visit = visits.get(visitId);
        Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
        FilledChecklist filled = json.filled(visit.getFilledChecklistJson());
        List<HandoverInput.Photo> photoList = photos.findByVisitIdOrderByFilenameAsc(visitId).stream()
                .map(p -> new HandoverInput.Photo(p.getId(), p.getFilename(), observation(p))).toList();
        List<TranscriptSegment> transcript = List.of();
        Set<String> photoNotes = new HashSet<>();
        for (VisitSourceEntity source : sources.findByVisitIdOrderByCreatedAtAsc(visitId)) {
            if (source.getPhotoFilename() != null && source.getFilename() != null) {
                photoNotes.add(source.getFilename());
                photoNotes.add("extra/" + source.getFilename());
            }
            if (source.getSourceType() != SourceType.TRANSCRIPT) continue;
            TranscriptDocument document = json.read(source.getRawContentJson(), TranscriptDocument.class);
            if (document != null) transcript = document.safeSegments();
        }
        TextExtractionResult text = runs.findByVisitIdOrderByCreatedAtDesc(visitId).stream()
                .map(PipelineRunEntity::getTextArtifactsJson).filter(s -> s != null && !s.isBlank()).findFirst()
                .map(this::text).orElse(null);
        return new HandoverInput(visitId, visit.getTitle(), visit.getCustomerName(), visit.getAddress(),
                visit.getVisitDate(), visit.getDetails(), checklist, filled, photoList, transcript,
                text == null || text.speakerRoles() == null ? Map.of() : text.speakerRoles(),
                text == null || text.mentionedHazards() == null ? List.of() : text.mentionedHazards(),
                optional(() -> floorPlans.orderedStream().findFirst().map(s -> s.floorPlans(visitId)).orElse(List.of())),
                optional(() -> offers.orderedStream().findFirst().map(s -> s.offers(visitId)).orElse(List.of())),
                optional(() -> funding.orderedStream().findFirst().flatMap(s -> s.fundingTotal(visitId)).orElse(null)),
                overrides.findByVisitId(visitId).stream().filter(ItemOverrideEntity::isLocked)
                        .map(ItemOverrideEntity::getItemId).collect(Collectors.toSet()),
                photoNotes,
                Instant.now(clock));
    }

    /** An optional section never breaks the handover. */
    private static <T> T optional(java.util.function.Supplier<T> section) {
        try {
            return section.get();
        } catch (RuntimeException e) {
            log.warn("Skipping optional handover section: {}", e.getMessage());
            return null;
        }
    }

    private PhotoObservation observation(VisitPhotoEntity photo) {
        try {
            return json.read(photo.getObservationJson(), PhotoObservation.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private TextExtractionResult text(String raw) {
        try {
            return json.read(raw, TextExtractionResult.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- rendering ----

    public String html(Handover handover, String token, String assetBase) {
        String base = "/handover/" + token;
        return HandoverHtml.render(handover, new HandoverHtml.Mode(false, base + ".pdf", assetBase,
                assetBase + "/reonic-wordmark.svg",
                photo -> base + "/photos/" + photo.photoId(),
                plan -> HandoverImages.dataUri(plan.contentType(), plan.image())));
    }

    public byte[] pdf(Handover handover) {
        String logo = HandoverImages.dataUri("image/png", HandoverPdf.bytes("/handover/reonic-wordmark.png"));
        String xhtml = HandoverHtml.render(handover, new HandoverHtml.Mode(true, null, null, logo,
                this::photoDataUri, (FloorPlan plan) -> HandoverImages.dataUri(plan.contentType(), plan.image())));
        String name = handover.header().customerName() == null ? handover.header().title() : handover.header().customerName();
        return HandoverPdf.render(xhtml, "Handover " + name);
    }

    private String photoDataUri(KeyPhoto photo) {
        byte[] jpeg = keyPhoto(photo.photoId());
        return jpeg == null ? "" : HandoverImages.dataUri("image/jpeg", jpeg);
    }

    /** The 3:2 preview of a photo of this visit. Only photos chosen for the handover are served. */
    public Optional<byte[]> sharedPhoto(Handover handover, UUID photoId) {
        boolean chosen = handover.photos().stream().anyMatch(p -> p.photoId().equals(photoId));
        return chosen ? Optional.ofNullable(keyPhoto(photoId)) : Optional.empty();
    }

    private byte[] keyPhoto(UUID photoId) {
        return photos.findById(photoId).map(p -> {
            try {
                return HandoverImages.keyPhoto(storage.get(p.getStorageKey()));
            } catch (RuntimeException e) {
                log.warn("Handover photo {} unavailable: {}", photoId, e.getMessage());
                return null;
            }
        }).orElse(null);
    }

    // ---- share links ----

    public enum Access { OK, REVOKED, UNKNOWN }

    public record Resolved(Access access, UUID visitId) {}

    /** The visit's active share link, created on first use. */
    @Transactional
    public HandoverShareEntity share(UUID visitId) {
        visits.get(visitId);
        return shares.findFirstByVisitIdAndRevokedAtIsNullOrderByCreatedAtDesc(visitId).orElseGet(() -> create(visitId));
    }

    @Transactional(readOnly = true)
    public Optional<HandoverShareEntity> activeShare(UUID visitId) {
        visits.get(visitId);
        return shares.findFirstByVisitIdAndRevokedAtIsNullOrderByCreatedAtDesc(visitId);
    }

    /** Revokes the current link and issues a new one. Old links stop working at once. */
    @Transactional
    public HandoverShareEntity rotate(UUID visitId) {
        revoke(visitId);
        return create(visitId);
    }

    @Transactional
    public void revoke(UUID visitId) {
        visits.get(visitId);
        Instant now = Instant.now(clock);
        for (HandoverShareEntity share : shares.findByVisitIdAndRevokedAtIsNull(visitId)) {
            share.setRevokedAt(now);
            shares.save(share);
        }
    }

    @Transactional(readOnly = true)
    public Resolved resolve(String token) {
        if (!validToken(token)) return new Resolved(Access.UNKNOWN, null);
        return shares.findByToken(token)
                .map(s -> new Resolved(s.active() ? Access.OK : Access.REVOKED, s.getVisitId()))
                .orElse(new Resolved(Access.UNKNOWN, null));
    }

    private HandoverShareEntity create(UUID visitId) {
        HandoverShareEntity share = new HandoverShareEntity();
        share.setVisitId(visitId);
        share.setToken(newToken());
        return shares.save(share);
    }

    static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static boolean validToken(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{32,64}");
    }
}
