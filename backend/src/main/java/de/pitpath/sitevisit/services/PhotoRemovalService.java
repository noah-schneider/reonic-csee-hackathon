package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.PhotoDetail;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.entities.*;
import de.pitpath.sitevisit.entities.base.BaseEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.repositories.*;
import de.pitpath.sitevisit.requests.ItemReminder;
import de.pitpath.sitevisit.requests.PhotoMarksRequest.Mark;
import de.pitpath.sitevisit.responses.PhotoUsageResponse;
import de.pitpath.sitevisit.responses.PhotoUsageResponse.Usage;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A single visit lock protects the preview check, link changes and removal.
 * The object store is touched only after the database transaction has committed. */
@Service
@RequiredArgsConstructor
public class PhotoRemovalService {
    private final VisitRepository visits;
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final ItemOverrideRepository overrides;
    private final PipelineRunRepository runs;
    private final VisitChecklistService checklists;
    private final VisitFiles files;
    private final VisitJson json;
    private final ChecklistEngine engine;
    private final ChecklistTemplateService templates;
    private final ImageThumbnailService images;

    @Transactional
    public PhotoUsageResponse usage(UUID id, UUID photoId) {
        return inspect(visits.lock(id), photoId).usage();
    }

    @Transactional
    public VisitChecklistResponse remove(UUID id, UUID photoId, String version, UUID replacementId) {
        VisitEntity visit = visits.lock(id);
        Plan plan = inspect(visit, photoId);
        PhotoUsageResponse preview = plan.usage();
        if (preview.blocked() != null) throw new ConflictException(preview.blocked());
        if (!preview.version().equals(version)) {
            throw new ConflictException("The visit changed. Review the photo links again.");
        }
        VisitPhotoEntity old = plan.photo();
        String key = old.getFilename();
        VisitPhotoEntity target = null;
        if (replacementId != null) {
            if (replacementId.equals(photoId)) throw new ConflictException("Choose a different photo");
            target = plan.photos().stream().filter(p -> p.getId().equals(replacementId)).findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Replacement photo not found in this visit"));
            if (preview.identicalOnly() && !target.getSha256().equals(old.getSha256())) {
                throw new ConflictException("Marks and confirmed details require an identical copy. Both photos have been kept.");
            }
        } else if (!preview.references().isEmpty()) {
            throw new ConflictException("This photo is still in use. Choose a replacement or cancel.");
        }
        transferDetails(visit, old, target);
        String next = target == null ? "" : target.getFilename();
        if (target != null) {
            transferMarks(old, target);
            replaceLinks(visit, plan, next);
        }
        // Literal quotations and captured transcripts are immutable. Resolve
        // their old display names through the same visit-local alias table.
        var redirects = new LinkedHashMap<>(visit.photoLinks());
        redirects.replaceAll((alias, destination) -> destination.equals(key) ? next : destination);
        redirects.put(key, next);
        for (String alias : plan.usedAliases()) redirects.put(alias, next);
        visit.setRetiredPhotoLinks(redirects);
        for (var photo : plan.photos()) {
            if (photo == old) continue;
            photo.setQualityJson(removeDuplicateHint(photo.getQualityJson(), key));
            photo.setObservationJson(removeDuplicateHint(photo.getObservationJson(), key));
        }
        files.deletePhotoAfterCommit(old.getStorageKey(), old.getThumbnailKey());
        photos.delete(old);
        photos.flush();
        return checklists.checklist(visit);
    }

    private record Plan(VisitPhotoEntity photo, List<VisitPhotoEntity> photos,
                        List<VisitSourceEntity> sources, List<ItemOverrideEntity> edits,
                        Map<String, IndexedItem> fields, Set<String> usedAliases, PhotoUsageResponse usage) {}

    private Plan inspect(VisitEntity visit, UUID photoId) {
        UUID id = visit.getId();
        var all = photos.findByVisitIdOrderByFilenameAsc(id);
        var photo = all.stream().filter(p -> photoId.equals(p.getId())).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found"));
        String key = photo.getFilename();
        var documents = sources.findByVisitIdOrderByCreatedAtAsc(id);
        var edits = overrides.findByVisitId(id);
        var fields = engine.indexById(templates.read(templates.get(visit.getChecklistTemplateId())));
        var aliases = new LinkedHashSet<String>();
        aliases.add(key);
        if (photo.getSourceFilename() != null) aliases.add(photo.getSourceFilename());
        visit.photoLinks().forEach((alias, dest) -> { if (key.equals(dest)) aliases.add(alias); });
        var links = new Scan(key, aliases);
        var uses = new LinkedHashSet<Usage>();
        var filled = json.filled(visit.getFilledChecklistJson());
        filled.items().forEach((field, value) -> {
            if (links.cites(value, image(fields, field))) uses.add(new Usage("Answer", title(fields, field)));
        });
        for (var edit : edits) {
            String field = edit.getItemId();
            if (links.cites(json.override(edit), image(fields, field))) {
                uses.add(new Usage("Answer", title(fields, field)));
            }
            if (links.cites(json.read(edit.getOriginalItemJson(), FilledItem.class), image(fields, field))) {
                uses.add(new Usage("Original answer", title(fields, field)));
            }
        }
        visit.reminders().forEach((field, reminder) -> {
            if (key.equals(reminder.photo())) uses.add(new Usage("Reminder", title(fields, field)));
        });
        boolean verified = false;
        for (var detail : visit.detailReviews()) {
            if (detail.state() != PhotoDetail.State.CONFIRMED) continue;
            boolean cited = detail.photoId().equals(photoId);
            verified |= cited;
            if (links.mentions(detail.value()) || cited) {
                uses.add(new Usage("Confirmed photo detail", detail.value()));
            }
        }
        if (links.mentions(visit.getNotes())) uses.add(new Usage("Note", "Appointment notes"));
        for (var flag : filled.flags()) {
            if (links.mentions(flag.text())) uses.add(new Usage("Visit note", flag.text()));
        }
        for (var source : documents) {
            boolean inText = links.mentions(source.getExtractedText());
            boolean inTranscript = links.mentions(source.getRawContentJson());
            if (inText || inTranscript || key.equals(source.getPhotoFilename()) || key.equals(source.getPhotoContext())) {
                String kind = switch (source.getSourceType()) {
                    case AUDIO_VOICE_NOTE -> "Voice note";
                    case TRANSCRIPT -> "Transcript";
                    default -> source.getPhotoFilename() == null ? "Document" : "Photo note";
                };
                uses.add(new Usage(kind, source.getFilename().replaceFirst("^extra/", "")));
            }
        }
        for (var other : all) {
            int n = 0;
            for (var mark : marks(other)) {
                n++;
                boolean mentioned = links.mentions(mark.comment());
                if (other == photo || mentioned) {
                    uses.add(new Usage("Mark " + n, mark.comment()));
                }
            }
        }
        String blocked = null;
        for (String alias : links.used) {
            boolean ambiguous = all.stream().anyMatch(other -> other != photo
                    && (alias.equalsIgnoreCase(other.getSourceFilename()) || alias.equalsIgnoreCase(other.getFilename())));
            if (ambiguous) blocked = "A note names more than one photo. Keep both until the reference is clear.";
        }
        if (runs.existsByVisitIdAndStatusIn(id, List.of(RunStatus.QUEUED, RunStatus.RUNNING))) {
            blocked = "Wait for the current analysis to finish, then check the links again.";
        }
        // Invalidate a preview when a concurrent edit touches a source, even
        // if the number of visible uses and their titles did not change.
        var versions = new TreeMap<String,String>();
        track(versions, visit);
        all.forEach(p -> track(versions, p));
        documents.forEach(d -> track(versions, d));
        edits.forEach(e -> track(versions, e));
        var refs = uses.stream().sorted(Comparator.comparing(Usage::kind).thenComparing(Usage::label)).toList();
        var token = images.sha256(json.write(List.of(photoId, versions, refs)).getBytes(StandardCharsets.UTF_8));
        return new Plan(photo, all, documents, edits, fields, links.used,
                new PhotoUsageResponse(token, refs, verified || !marks(photo).isEmpty(), blocked));
    }

    private static void track(Map<String,String> versions, BaseEntity row) {
        versions.put(row.getId().toString(), String.valueOf(row.getUpdatedAt()));
    }

    private static String title(Map<String,IndexedItem> fields, String id) {
        var entry = fields.get(id);
        return entry == null || entry.item().title() == null ? id : entry.item().title();
    }

    private static boolean image(Map<String,IndexedItem> fields, String id) {
        return fields.containsKey(id) && "Image".equals(fields.get(id).item().type());
    }

    private static class Scan {
        private final String key;
        private final Map<String, Pattern> labels = new HashMap<>();
        private final Set<String> used = new HashSet<>();

        Scan(String key, Set<String> aliases) {
            this.key = key;
            for (String alias : aliases) {
                labels.put(alias, Pattern.compile("(?<![\\p{L}\\p{N}_-])" + Pattern.quote(alias)
                        + "(?![\\p{L}\\p{N}_-])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
            }
        }

        boolean mentions(String text) {
            if (text == null) return false;
            boolean found = false;
            for (var entry : labels.entrySet()) {
                if (entry.getValue().matcher(text).find()) {
                    used.add(entry.getKey());
                    found = true;
                }
            }
            return found;
        }

        boolean cites(FilledItem item, boolean image) {
            if (item == null) return false;
            boolean used = mentions(item.note());
            if (item.evidence() != null) {
                for (Evidence e : item.evidence()) {
                    used |= mentions(e.quote()) || ("photo".equals(e.type()) && key.equals(e.file()));
                }
            }
            if (image && item.value() instanceof Map<?,?> slots) {
                for (Object names : slots.values()) {
                    if (names instanceof List<?> list && list.contains(key)) used = true;
                }
            } else if (item.value() instanceof String value) {
                used |= mentions(value);
            }
            return used;
        }
    }

    private List<Mark> marks(VisitPhotoEntity photo) {
        var marks = json.read(photo.getMarksJson(), Mark[].class);
        return marks == null ? List.of() : List.of(marks);
    }

    /** Unconfirmed suggestions belong only to their source image. Keep an
     * installer's verified facts on an identical copy and detect disagreements. */
    private void transferDetails(VisitEntity visit, VisitPhotoEntity old, VisitPhotoEntity target) {
        var original = visit.detailReviews();
        if (original.stream().noneMatch(d -> d.photoId().equals(old.getId()))) return;
        var kept = new ArrayList<>(original);
        kept.removeIf(detail -> detail.photoId().equals(old.getId()));
        if (target != null && target.getSha256().equals(old.getSha256())) {
            for (var source : original) {
                if (!source.photoId().equals(old.getId())) continue;
                var existing = kept.stream().filter(d -> d.photoId().equals(target.getId())
                        && d.kind() == source.kind()).findFirst();
                if (existing.isEmpty()) {
                    kept.add(source.movedTo(target.getId()));
                } else if (source.state() == PhotoDetail.State.CONFIRMED
                        && (existing.get().state() != source.state() || !existing.get().value().equals(source.value())
                        || !existing.get().itemId().equals(source.itemId()))) {
                    throw new ConflictException("The photos have different reviewed details. Both have been kept.");
                }
            }
        }
        visit.setPhotoDetailReviews(kept);
    }

    private void transferMarks(VisitPhotoEntity source, VisitPhotoEntity target) {
        if (marks(source).isEmpty()) return;
        var all = new ArrayList<>(marks(target));
        all.addAll(marks(source));
        if (all.size() > 100) throw new ConflictException("Too many marks to transfer. Both photos have been kept.");
        target.setMarksJson(json.write(all));
        target.setMarksVersion(target.getMarksVersion() + 1);
    }

    private void replaceLinks(VisitEntity visit, Plan plan, String next) {
        String key = plan.photo().getFilename();
        var fill = json.filled(visit.getFilledChecklistJson());
        var items = new LinkedHashMap<>(fill.items());
        items.replaceAll((id, item) -> replace(item, image(plan.fields(), id), key, next));
        if (!items.equals(fill.items())) {
            visit.setFilledChecklistJson(json.write(new FilledChecklist(items, fill.flags())));
        }
        for (var edit : plan.edits()) {
            boolean image = image(plan.fields(), edit.getItemId());
            var value = json.override(edit);
            var revised = replace(value, image, key, next);
            var original = json.read(edit.getOriginalItemJson(), FilledItem.class);
            var restored = replace(original, image, key, next);
            if (!Objects.equals(original, restored)) {
                edit.setOriginalItemJson(json.write(restored));
                edit.setVoiceTurn(null);
            }
            if (!value.equals(revised)) {
                edit.setValueJson(json.write(revised.value()));
                edit.setEvidenceJson(revised.evidence() == null ? null : json.write(revised.evidence()));
                edit.setVoiceTurn(null);
            }
        }
        for (var source : plan.sources()) {
            if (key.equals(source.getPhotoContext())) source.setPhotoContext(next);
            if (key.equals(source.getPhotoFilename())) source.setPhotoFilename(next);
        }
        visit.reminders().forEach((id, reminder) -> {
            if (key.equals(reminder.photo())) visit.remind(id, new ItemReminder(reminder.reason(), next));
        });
    }

    // A voice undo token can outlive a removed photo. Never let it recreate
    // references to a deleted file, including in a conditionally hidden field.
    static FilledItem forUndo(FilledItem item, boolean image, Map<String, String> retired) {
        if (item == null || retired.isEmpty()) return item;
        var current = item;
        for (var link : retired.entrySet()) {
            var next = replace(current, image, link.getKey(), link.getValue());
            if (link.getValue().isEmpty() && !Objects.equals(current, next)) return null;
            current = next;
        }
        return current;
    }

    /** Replace structured links only. Leave unrelated answers, quotes, and operator locks intact. */
    private static FilledItem replace(FilledItem item, boolean image, String key, String next) {
        if (item == null) return null;
        Object value = item.value();
        if (image && value instanceof Map<?,?> slots) {
            var changed = new LinkedHashMap<String,Object>();
            slots.forEach((slot, raw) -> {
                if (!(slot instanceof String id) || !(raw instanceof List<?> names)) {
                    throw new ConflictException("A photo field cannot be updated. Both photos have been kept.");
                }
                changed.put(id, names.contains(key)
                        ? names.stream().map(f -> key.equals(f) ? next : f).distinct().toList() : raw);
            });
            value = changed;
        }
        var evidence = item.evidence();
        if (evidence != null && evidence.stream().anyMatch(e -> "photo".equals(e.type()) && key.equals(e.file()))) {
            evidence = evidence.stream().map(e -> "photo".equals(e.type()) && key.equals(e.file())
                    ? Evidence.photo(next) : e).distinct().toList();
        }
        return new FilledItem(value, item.status(), item.confidence(), evidence, item.note());
    }

    // A similarity hint is metadata about a pair, not evidence that follows
    // an operator-selected replacement. Clear the hint if its partner leaves.
    private String removeDuplicateHint(String raw, String key) {
        if (raw == null) return null;
        ObjectNode node = json.read(raw, ObjectNode.class);
        boolean changed = false;
        if (key.equals(node.path("duplicateOf").asText(null))) {
            node.remove("duplicateOf");
            changed = true;
        }
        for (JsonNode part : List.of(node, node.path("pixelStats"))) {
            if (part instanceof ObjectNode stats && key.equals(stats.path("likelyDuplicateOf").asText(null))) {
                stats.remove("likelyDuplicateOf");
                stats.remove("exactDuplicate");
                changed = true;
            }
        }
        return changed ? json.write(node) : raw;
    }
}
