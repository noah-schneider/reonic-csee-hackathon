package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.AppProperties;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.entities.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.PipelineOrchestrator;
import de.pitpath.sitevisit.pipeline.spi.FollowUpGenerator;
import de.pitpath.sitevisit.pipeline.spi.PhotoPreProcessor;
import de.pitpath.sitevisit.repositories.*;
import de.pitpath.sitevisit.requests.*;
import de.pitpath.sitevisit.responses.*;
import de.pitpath.sitevisit.storage.ContentStorageService;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@RequiredArgsConstructor
public class VisitService {

    private static final Logger log = LoggerFactory.getLogger(VisitService.class);
    private final VisitRepository visits;
    private final VisitPhotoRepository photos;
    private final VisitFloorPlanRepository floorPlans;
    private final VisitSourceRepository sources;
    private final PipelineRunRepository runs;
    private final ItemOverrideRepository overrides;
    private final ChecklistTemplateService templates;
    private final ChecklistEngine engine;
    private final ContentStorageService storage;
    private final ImageThumbnailService images;
    private final VisitJson json;
    private final PhotoPreProcessor preProcessor;
    private final PhotoReferences photoReferences;
    private final VisitChecklistState state;
    private final VisitInputFolder inputFolders;
    private final AppProperties properties;
    private final OpenAiProperties model;
    private final PipelineOrchestrator pipeline;
    private final FollowUpGenerator followUp;
    private final WhatsAppQuestions whatsAppQuestions;
    private final PipelineTracer tracer;

    public List<VisitResponse> list() {
        return visits.findAllByOrderByCreatedAtDesc().stream().map(VisitResponse::from).toList();
    }

    public VisitEntity get(UUID id) {
        return visits.findById(id).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
    }

    @Transactional
    public VisitResponse create(VisitRequest request) {
        ChecklistTemplateEntity template = request.checklistTemplateId() == null
                ? templates.getDefault() : templates.get(request.checklistTemplateId());
        var visit = new VisitEntity();
        visit.setChecklistTemplateId(template.getId());
        if (request.details() != null) visit.setDetails(request.details());
        updateFields(visit, request.title(), request.visitDate(), request.customerName(), request.address(), request.notes());
        return VisitResponse.from(visits.save(visit));
    }

    @Transactional
    public VisitResponse update(UUID id, VisitUpdateRequest request) {
        VisitEntity visit = lock(id);
        if (request.details() != null) visit.setDetails(request.details());
        updateFields(visit, request.title(), request.visitDate(), request.customerName(), request.address(), request.notes());
        return VisitResponse.from(visits.saveAndFlush(visit));
    }

    @Transactional
    public void delete(UUID id) {
        VisitEntity visit = lock(id);
        if (runs.existsByVisitIdAndStatusIn(id, List.of(RunStatus.QUEUED, RunStatus.RUNNING))) {
            throw new ConflictException("Wait for the active pipeline run to finish before deleting this visit");
        }
        List<String> keys = new ArrayList<>();
        photos.findByVisitIdOrderByFilenameAsc(id).forEach(photo -> {
            keys.add(photo.getStorageKey());
            if (photo.getThumbnailKey() != null) keys.add(photo.getThumbnailKey());
        });
        sources.findByVisitIdOrderByCreatedAtAsc(id).forEach(source -> {
            if (source.getStorageKey() != null) keys.add(source.getStorageKey());
        });
        floorPlans.findByVisitIdOrderByCreatedAtAsc(id).forEach(plan -> keys.add(plan.getStorageKey()));
        visits.delete(visit);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                keys.forEach(VisitService.this::deleteObject);
            }
        });
    }

    private static void updateFields(VisitEntity visit, String title, LocalDate date, String customer, String address, String notes) {
        visit.setTitle(title.trim());
        visit.setVisitDate(date);
        visit.setCustomerName(customer);
        visit.setAddress(address);
        visit.setNotes(notes);
    }

    @Transactional
    public VisitPhotoResponse uploadPhoto(UUID id, String filename, String mime, byte[] bytes, boolean updateChecklist) {
        VisitEntity visit = lock(id);
        String safeName = requireFilename(filename);
        if (mime == null || !mime.matches("image/[a-zA-Z0-9.+-]{1,120}") || bytes.length == 0) {
            throw new BadRequestException("Upload a nonempty image with an image content type");
        }
        String sha256 = images.sha256(bytes);
        Optional<VisitPhotoEntity> existing = photos.findByVisitIdAndFilename(id, safeName);
        if (existing.isPresent()) {
            if (sha256.equals(existing.get().getSha256())) return photoResponse(existing.get());
            throw new ConflictException("A different photo already uses this filename");
        }

        ImageThumbnailService.ImageMetadata image = images.inspectAndThumbnail(bytes);
        if (image.width() == null || image.thumbnailJpeg() == null) {
            throw new BadRequestException("Could not decode the photo. Upload a JPEG or PNG image");
        }
        String key = id + "/photos/" + UUID.randomUUID();
        store(key, bytes, mime);
        store(key + "-thumb", image.thumbnailJpeg(), "image/jpeg");
        var entity = new VisitPhotoEntity();
        entity.setVisitId(id);
        entity.setFilename(safeName);
        entity.setContentType(mime);
        entity.setSizeBytes(bytes.length);
        entity.setSha256(sha256);
        entity.setStorageKey(key);
        entity.setThumbnailKey(key + "-thumb");
        entity.setWidth(image.width());
        entity.setHeight(image.height());
        PhotoInput input = new PhotoInput(null, safeName, mime, sha256, () -> bytes, null);
        PixelStats stats = preProcessor.preProcess(List.of(input)).get(safeName);
        if (stats != null) {
            var match = photos.findFirstByVisitIdAndSha256OrderByCreatedAtAsc(id, sha256);
            if (match.isPresent()) {
                stats = new PixelStats(stats.width(), stats.height(), stats.sharpnessScore(), stats.meanBrightness(),
                        stats.dHashHex(), stats.likelyBlurry(), stats.likelyDark(), match.get().getFilename(), true);
            }
            entity.setQualityJson(json.write(stats));
        }
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        return photoResponse(photos.save(entity));
    }

    public List<VisitPhotoResponse> listPhotos(UUID id) {
        get(id);
        return photos.findByVisitIdOrderByFilenameAsc(id).stream().map(this::photoResponse).toList();
    }

    @Transactional
    public VisitPhotoResponse reviewPhoto(UUID id, UUID photoId, boolean accepted) {
        VisitPhotoEntity photo = photos.findByIdAndVisitId(photoId, id)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        photo.setQualityAcceptedAt(accepted ? Instant.now() : null);
        return photoResponse(photos.save(photo));
    }

    public PhotoContent photoContent(UUID id, UUID photoId, String variant) {
        VisitPhotoEntity photo = photos.findByIdAndVisitId(photoId, id)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        return switch (variant) {
            case "original" -> new PhotoContent(photo.getSha256(), photo.getContentType(), photo.getStorageKey());
            case "thumb" -> {
                if (photo.getThumbnailKey() == null) throw new ResourceNotFoundException("Photo thumbnail not found");
                yield new PhotoContent(photo.getSha256(), "image/jpeg", photo.getThumbnailKey());
            }
            default -> throw new BadRequestException("Photo variant must be original or thumb");
        };
    }

    public byte[] readPhoto(PhotoContent content) {
        return storage.get(content.key());
    }

    private VisitPhotoResponse photoResponse(VisitPhotoEntity photo) {
        return VisitPhotoResponse.from(photo, json.read(photo.getObservationJson(), PhotoObservation.class),
                json.read(photo.getQualityJson(), PixelStats.class));
    }

    @Transactional
    public VisitSourceResponse appendTranscript(UUID id, TranscriptDocument incoming, boolean updateChecklist) {
        VisitEntity visit = lock(id);
        if (incoming == null || incoming.safeSegments().isEmpty()) {
            throw new BadRequestException("Choose a transcript with at least one passage");
        }
        var previous = sources.findByVisitIdOrderByCreatedAtAsc(id).stream()
                .filter(s -> s.getSourceType() == SourceType.TRANSCRIPT).findFirst().orElse(null);
        if (previous == null) {
            if (updateChecklist) pipeline.queueAfterUpload(visit);
            return uploadTranscript(id, incoming);
        }
        var original = sourceResponse(previous);
        var segments = new ArrayList<>(original.transcript().safeSegments());
        int offset = segments.size() - incoming.segments().size();
        if (offset >= 0 && segments.subList(offset, segments.size()).equals(incoming.segments())) return original;
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        segments.addAll(incoming.segments());
        return uploadTranscript(id, new TranscriptDocument(original.transcript().meetingName(), segments));
    }

    @Transactional
    public VisitSourceResponse uploadTranscript(UUID id, TranscriptDocument document) {
        lock(id);
        if (document == null || document.segments() == null || document.segments().stream().anyMatch(segment ->
                segment == null || segment.speaker() == null || segment.text() == null || !Double.isFinite(segment.timeSeconds())
                        || segment.timeSeconds() < 0)) {
            throw new BadRequestException("Transcript needs segments with a speaker, text, and nonnegative timeSeconds");
        }
        String serialized = json.write(document);
        sources.deleteByVisitIdAndSourceType(id, SourceType.TRANSCRIPT);
        var source = source(id, SourceType.TRANSCRIPT, "transcript.json", "application/json",
                serialized.getBytes(StandardCharsets.UTF_8));
        source.setRawContentJson(serialized);
        return sourceResponse(sources.save(source));
    }

    @Transactional
    public VisitSourceResponse uploadAudio(UUID id, String filename, String mime, byte[] bytes, boolean immediate,
                                          UUID contextPhotoId, String transcript, boolean updateChecklist) {
        VisitEntity visit = lock(id);
        if (bytes.length == 0) throw new BadRequestException("Upload a nonempty voice note");
        String name = "extra/" + requireFilename(filename);
        String type = mime == null ? "application/octet-stream" : mime;
        if (!type.matches("(audio|video|application)/[a-zA-Z0-9.+-]{1,115}")) {
            throw new BadRequestException("Invalid audio content type");
        }
        requireUniqueSource(id, name);
        var audio = source(id, SourceType.AUDIO_VOICE_NOTE, name, type, bytes);
        audio.setPhotoContext(photoFilename(id, contextPhotoId));
        if (transcript != null && !transcript.isBlank()) {
            if (transcript.length() > 100_000) throw new BadRequestException("Recording transcript is too long");
            audio.setExtractedText(transcript);
        }
        String key = id + "/audio/" + UUID.randomUUID();
        store(key, bytes, type);
        audio.setStorageKey(key);
        if (immediate && audio.getExtractedText() == null) {
            audio.setExtractedText(pipeline.transcribeVoiceNote(id, bytes, filename, type));
        }
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        photoReferences.resolve(audio);
        return sourceResponse(sources.save(audio));
    }

    @Transactional
    public VisitSourceResponse uploadDocument(UUID id, String filename, String text) {
        return uploadDocument(id, filename, text, null, false);
    }

    private String photoFilename(UUID visitId, UUID photoId) {
        if (photoId == null) return null;
        return photos.findByIdAndVisitId(photoId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found")).getFilename();
    }

    @Transactional
    public VisitSourceResponse uploadDocument(UUID id, String filename, String text, UUID photoId, boolean updateChecklist) {
        VisitEntity visit = lock(id);
        String name = "extra/" + requireFilename(filename);
        if (text == null || text.isBlank()) throw new BadRequestException("The document is empty");
        requireUniqueSource(id, name);
        var source = source(id, SourceType.EXTRA_DOCUMENT, name, "text/plain", text.getBytes(StandardCharsets.UTF_8));
        source.setPhotoFilename(photoFilename(id, photoId));
        source.setExtractedText(text);
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        return sourceResponse(sources.save(source));
    }

    public List<VisitSourceResponse> listSources(UUID id) {
        get(id);
        return sources.findByVisitIdOrderByCreatedAtAsc(id).stream().map(this::sourceResponse).toList();
    }

    private void requireUniqueSource(UUID id, String name) {
        if (sources.findByVisitIdOrderByCreatedAtAsc(id).stream().anyMatch(source -> name.equals(source.getFilename()))) {
            throw new ConflictException("A visit source already uses this filename");
        }
    }

    private VisitSourceEntity source(UUID id, SourceType type, String filename, String mime, byte[] bytes) {
        var source = new VisitSourceEntity();
        source.setVisitId(id);
        source.setSourceType(type);
        source.setFilename(filename);
        source.setContentType(mime);
        source.setSha256(images.sha256(bytes));
        return source;
    }

    private VisitSourceResponse sourceResponse(VisitSourceEntity source) {
        return VisitSourceResponse.from(source, json.read(source.getRawContentJson(), TranscriptDocument.class));
    }

    public FilledChecklist exportChecklist(UUID id) {
        return json.filled(get(id).getFilledChecklistJson());
    }

    @Transactional(readOnly = true)
    public VisitChecklistResponse checklist(UUID id) {
        return checklist(get(id));
    }

    private VisitChecklistResponse checklist(VisitEntity visit) {
        ChecklistTemplateEntity entity = templates.get(visit.getChecklistTemplateId());
        Checklist checklist = templates.read(entity);
        FilledChecklist fill = json.filled(visit.getFilledChecklistJson());
        Map<String, VisitChecklistResponse.LockedOverride> locked = new LinkedHashMap<>();
        overrides.findByVisitId(visit.getId()).stream().filter(ItemOverrideEntity::isLocked).forEach(override ->
                locked.put(override.getItemId(), new VisitChecklistResponse.LockedOverride(true, override.getUpdatedAt(),
                        json.read(override.getOriginalItemJson(), FilledItem.class))));
        List<VisitPhotoResponse> responses = photos.findByVisitIdOrderByFilenameAsc(visit.getId()).stream()
                .map(this::photoResponse).toList();
        var options = whatsAppQuestions.available(checklist, forCustomer(visit, checklist, fill));
        return new VisitChecklistResponse(ChecklistTemplateResponse.Summary.from(entity), checklist, fill.items(),
                Map.copyOf(locked), engine.hiddenItemIds(checklist, fill), responses, fill.flags(),
                engine.computeStats(checklist, fill), !model.isConfigured(),
                options.questions(), options.siteChecks());
    }

    @Transactional
    public VisitChecklistResponse override(UUID id, String itemId, ItemOverrideRequest request) {
        VisitEntity visit = lock(id);
        Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
        IndexedItem indexed = engine.indexById(checklist).get(itemId);
        if (indexed == null || !indexed.item().isFillable()) throw new ResourceNotFoundException("Fillable checklist item not found");
        FilledItem value = request.toItem();
        FilledChecklist single = new FilledChecklist(Map.of(itemId, value), List.of());
        List<ValidationIssue> errors = engine.validateFill(checklist, single).stream()
                .filter(issue -> "error".equals(issue.level())).toList();
        if (!errors.isEmpty()) throw new BadRequestException("Invalid checklist answer. " + errors);
        validateOperatorEvidence(id, indexed.item(), value);
        ItemOverrideEntity entry = overrides.findByVisitIdAndItemId(id, itemId).orElseGet(ItemOverrideEntity::new);
        if (entry.getId() == null) {
            entry.setOriginalItemJson(json.write(json.filled(visit.getFilledChecklistJson()).items().get(itemId)));
        }
        entry.setVisitId(id);
        entry.setItemId(itemId);
        entry.setLocked(true);
        entry.setValueJson(json.write(value.value()));
        entry.setStatus(value.status().wire());
        entry.setEvidenceJson(value.evidence() == null ? null : json.write(value.evidence()));
        entry.setNote(value.note());
        overrides.saveAndFlush(entry);
        FilledChecklist updated = state.apply(checklist, json.filled(visit.getFilledChecklistJson()), state.locked(id));
        visit.setFilledChecklistJson(json.write(updated));
        visits.save(visit);
        return checklist(visit);
    }

    @Transactional
    public VisitChecklistResponse restore(UUID id, String itemId) {
        VisitEntity visit = lock(id);
        var existing = overrides.findByVisitIdAndItemId(id, itemId);
        if (existing.isEmpty()) return checklist(visit);
        if (runs.existsByVisitIdAndStatusIn(id, List.of(RunStatus.QUEUED, RunStatus.RUNNING))) {
            throw new ConflictException("Wait for the current run to finish before restoring the visit answer");
        }
        ItemOverrideEntity entry = existing.get();
        if (entry.getOriginalItemJson() == null) throw new ConflictException("Original answer unavailable");
        FilledItem original = json.read(entry.getOriginalItemJson(), FilledItem.class);
        Checklist template = templates.read(templates.get(visit.getChecklistTemplateId()));
        FilledChecklist current = json.filled(visit.getFilledChecklistJson());
        Map<String, FilledItem> items = new LinkedHashMap<>(current.items());
        if (original == null) items.remove(itemId);
        else items.put(itemId, original);
        overrides.delete(entry);
        overrides.flush();
        visit.setFilledChecklistJson(json.write(state.apply(template, new FilledChecklist(items, current.flags()), state.locked(id))));
        visits.save(visit);
        return checklist(visit);
    }

    private void validateOperatorEvidence(UUID id, ChecklistItem item, FilledItem value) {
        List<Evidence> evidence = value.evidence() == null ? List.of() : value.evidence();
        if (!"Image".equals(item.type()) && evidence.isEmpty()) return;
        Set<String> filenames = new HashSet<>();
        photos.findByVisitIdOrderByFilenameAsc(id).forEach(photo -> filenames.add(photo.getFilename()));
        if ("Image".equals(item.type()) && value.value() instanceof Map<?, ?> slots) {
            for (Object files : slots.values()) {
                if (!(files instanceof Collection<?> names) || names.stream().anyMatch(file -> !filenames.contains(file))) {
                    throw new BadRequestException("An image slot may only cite uploaded visit photos");
                }
            }
        }
        List<VisitSourceEntity> visitSources = evidence.isEmpty() ? List.of() : sources.findByVisitIdOrderByCreatedAtAsc(id);
        for (Evidence citation : evidence) {
            if ("photo".equals(citation.type()) && filenames.contains(citation.file())) continue;
            if ("transcript".equals(citation.type()) && citation.quote() != null && !citation.quote().isBlank()
                    && visitSources.stream().anyMatch(source -> containsQuote(source, citation))) continue;
            throw new BadRequestException("An evidence citation does not match an uploaded visit source");
        }
    }

    private boolean containsQuote(VisitSourceEntity source, Evidence citation) {
        if (citation.file() != null) {
            return source.getFilename().equals(citation.file()) && source.getExtractedText() != null
                    && source.getExtractedText().contains(citation.quote());
        }
        if (source.getSourceType() != SourceType.TRANSCRIPT || citation.segment() == null) return false;
        List<TranscriptSegment> segments = json.read(source.getRawContentJson(), TranscriptDocument.class).safeSegments();
        int i = citation.segment();
        return i >= 0 && i < segments.size() && segments.get(i).text().contains(citation.quote());
    }

    private FilledChecklist forCustomer(VisitEntity visit, Checklist checklist, FilledChecklist filled) {
        // Limit the draft to the work ordered, without altering the stored checklist or its decisions.
        String scope = visit.getDetails() == null ? null : visit.getDetails().scope();
        if ("pv".equals(scope) || "hp".equals(scope)) {
            var items = new LinkedHashMap<>(filled.items());
            for (var index : engine.indexAllItems(checklist)) {
                if (!index.item().isFillable()) continue;
                boolean other = "pv".equals(scope)
                        ? "Heat pump".equals(index.blockName()) || "Heat pump".equals(index.segmentName())
                        : "PV".equals(index.blockName()) || "PV system".equals(index.segmentName());
                var answer = items.get(index.item().id());
                if (other && (answer == null || answer.status() != FillStatus.FILLED)) {
                    items.put(index.item().id(), new FilledItem(null,
                            FillStatus.NOT_APPLICABLE, null, null, null));
                }
            }
            filled = new FilledChecklist(items, filled.flags());
        }
        return filled;
    }

    public FollowUpDraft followUp(UUID id, FollowUpRequest request) {
        VisitEntity visit = get(id);
        Checklist checklist = templates.read(templates.get(visit.getChecklistTemplateId()));
        FilledChecklist filled = json.filled(visit.getFilledChecklistJson());
        List<WhatsAppQuestions.Question> questions = null;
        if ("whatsapp".equals(request.channel())) {
            questions = whatsAppQuestions.available(checklist, forCustomer(visit, checklist, filled))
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

    @Transactional
    public VisitResponse importFolder(FolderImportRequest request) {
        try {
            Path root = Path.of(properties.visitImportDir()).toRealPath();
            Path supplied = Path.of(request.folder());
            if (!supplied.isAbsolute()) supplied = root.resolve(supplied);
            Path folder = supplied.normalize();
            if (!folder.startsWith(root) || folder.equals(root)) throw new BadRequestException("Folder must be inside the visit import directory");
            if (!folder.getFileName().toString().equals("input")) folder = folder.resolve("input");
            for (Path component : root.relativize(folder)) {
                root = root.resolve(component);
                if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new BadRequestException("Visit input folder not found");
            }
            VisitInputFolder.Input input = inputFolders.read(folder);
            VisitRequest visitRequest = request.visit();
            if (visitRequest == null) {
                String title = input.transcript() == null ? null : input.transcript().meetingName();
                if (title == null || title.isBlank()) title = "Site visit";
                visitRequest = new VisitRequest(title.substring(0, Math.min(title.length(), 255)), null, null, null, null, null, null);
            }
            VisitResponse visit = create(visitRequest);
            if (input.transcript() != null) uploadTranscript(visit.id(), input.transcript());
            for (VisitInputFolder.PhotoFile photo : input.photos()) {
                uploadPhoto(visit.id(), photo.filename(), photo.contentType(), photo.bytes(), false);
            }
            for (ExtraDocument doc : input.extraDocuments()) {
                uploadDocument(visit.id(), doc.filename().substring("extra/".length()), doc.text());
            }
            return visit;
        } catch (IOException | java.nio.file.InvalidPathException e) {
            throw new BadRequestException("Could not read the visit input folder");
        }
    }

    private VisitEntity lock(UUID id) {
        return visits.findForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
    }

    private static String requireFilename(String filename) {
        if (filename == null || filename.isBlank() || filename.length() > 240 || filename.startsWith(".")
                || filename.contains("/") || filename.contains("\\") || filename.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestException("Invalid upload filename");
        }
        return filename;
    }

    private void store(String key, byte[] bytes, String type) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) deleteObject(key);
            }
        });
        storage.put(key, bytes, type);
    }

    private void deleteObject(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("Could not remove a stored visit file: {}", e.getClass().getSimpleName());
        }
    }

    public record PhotoContent(String sha256, String contentType, String key) {}
}
