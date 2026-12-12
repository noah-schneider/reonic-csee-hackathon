package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.IndexedItem;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.handover.HandoverModels.Origin;
import de.pitpath.sitevisit.handover.HandoverModels.Owner;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Read-only view of a visit's answers limited to the visible fields of the ordered work. */
final class Answers {

    private static final Pattern SELLER = Pattern.compile(
            "consultant|installer|berater|technician|techniker|planner|planer|sales|vertrieb|monteur|energieberater|heizungsbauer",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CUSTOMER = Pattern.compile(
            "homeowner|owner|customer|kunde|kundin|eigentümer|eigentuemer|bewohner|tenant|mieter",
            Pattern.CASE_INSENSITIVE);

    final String scope;
    final FilledChecklist filled;
    private final ChecklistEngine engine;
    private final Map<String, IndexedItem> index;
    private final Set<String> hidden;
    private final List<TranscriptSegment> transcript;
    private final Map<String, Owner> speakers;
    private final Map<String, String> declaredSpeakers;
    private final Set<String> overridden;
    private final Set<String> photoNotes;
    private final CustomerReported reported = CustomerReported.standard();

    Answers(ChecklistEngine engine, HandoverInput in) {
        this.engine = engine;
        this.index = engine.indexById(in.checklist());
        this.scope = scope(in, index);
        this.filled = forScope(in.filled(), index, scope);
        this.hidden = engine.hiddenItemIds(in.checklist(), this.filled);
        this.transcript = in.transcript() == null ? List.of() : in.transcript();
        this.declaredSpeakers = in.details() == null || in.details().speakers() == null ? Map.of() : in.details().speakers();
        this.speakers = speakers(declaredSpeakers, in.extractedSpeakerRoles());
        this.overridden = in.overriddenItems() == null ? Set.of() : in.overriddenItems();
        this.photoNotes = in.photoNoteFiles() == null ? Set.of() : in.photoNoteFiles();
    }

    /** pv, hp or both: the ordered work from the visit details, otherwise what the checklist still covers. */
    static String scope(HandoverInput in, Map<String, IndexedItem> index) {
        String declared = in.details() == null ? null : in.details().scope();
        if ("pv".equals(declared) || "hp".equals(declared) || "both".equals(declared)) return declared;
        boolean pv = activeTrade(in.filled(), index, true);
        boolean hp = activeTrade(in.filled(), index, false);
        return pv == hp ? "both" : pv ? "pv" : "hp";
    }

    private static boolean activeTrade(FilledChecklist filled, Map<String, IndexedItem> index, boolean pv) {
        return index.values().stream().filter(i -> i.item().isFillable() && trade(i) == (pv ? 1 : 2))
                .map(i -> filled.items().get(i.item().id()))
                .anyMatch(a -> a != null && a.status() != FillStatus.NOT_APPLICABLE && a.status() != FillStatus.MISSING);
    }

    /** 1 = PV, 2 = heat pump, 0 = shared. Mirrors the scope filter of the customer follow-up. */
    static int trade(IndexedItem i) {
        if ("PV".equals(i.blockName()) || "PV system".equals(i.segmentName())) return 1;
        if ("Heat pump".equals(i.blockName()) || "Heat pump".equals(i.segmentName())) return 2;
        return 0;
    }

    private static FilledChecklist forScope(FilledChecklist filled, Map<String, IndexedItem> index, String scope) {
        Map<String, FilledItem> items = new LinkedHashMap<>(filled.items() == null ? Map.of() : filled.items());
        if (!"both".equals(scope)) {
            int other = "pv".equals(scope) ? 2 : 1;
            for (IndexedItem i : index.values()) {
                if (!i.item().isFillable() || trade(i) != other) continue;
                FilledItem answer = items.get(i.item().id());
                if (answer == null || answer.status() != FillStatus.FILLED) {
                    items.put(i.item().id(), new FilledItem(null, FillStatus.NOT_APPLICABLE, null, null, null));
                }
            }
        }
        return new FilledChecklist(items, filled.flags() == null ? List.of() : filled.flags());
    }

    static Map<String, Owner> speakers(Map<String, String> declared, Map<String, String> extracted) {
        Map<String, Owner> roles = new LinkedHashMap<>();
        for (Map<String, String> source : java.util.Arrays.asList(extracted, declared)) {
            if (source == null) continue;
            source.forEach((speaker, description) -> {
                Owner role = role(description);
                if (role != null) roles.put(speaker, role);
            });
        }
        return roles;
    }

    static Owner role(String description) {
        if (description == null) return null;
        if (SELLER.matcher(description).find()) return Owner.CONSULTANT;
        if (CUSTOMER.matcher(description).find()) return Owner.CUSTOMER;
        return null;
    }

    /** The consultant's own description, e.g. "Franziska Lehmann, consultant from Spreewald Energie". */
    static String consultant(Map<String, String> declared) {
        if (declared == null) return null;
        return declared.values().stream().filter(d -> role(d) == Owner.CONSULTANT).findFirst().orElse(null);
    }

    Optional<IndexedItem> item(String id) {
        return Optional.ofNullable(index.get(id));
    }

    Collection<IndexedItem> items() {
        return index.values();
    }

    boolean visible(String id) {
        IndexedItem i = index.get(id);
        if (i == null || hidden.contains(id)) return false;
        FilledItem answer = filled.items().get(id);
        return answer == null || answer.status() != FillStatus.NOT_APPLICABLE;
    }

    FilledItem answer(String id) {
        return visible(id) ? filled.items().get(id) : null;
    }

    FillStatus status(String id) {
        FilledItem a = answer(id);
        return a == null ? null : a.status();
    }

    boolean isFilled(String id) {
        return status(id) == FillStatus.FILLED && !display(id).isBlank();
    }

    /** The first visible, filled field of the given ids, for fields that exist once per trade. */
    Optional<String> firstFilled(List<String> ids) {
        return ids == null ? Optional.empty() : ids.stream().filter(this::isFilled).findFirst();
    }

    /** The first visible field of the given ids. */
    Optional<String> firstVisible(List<String> ids) {
        return ids == null ? Optional.empty() : ids.stream().filter(this::visible).findFirst();
    }

    boolean hasPart(String id, List<String> parts) {
        IndexedItem i = index.get(id);
        FilledItem a = answer(id);
        if (i == null || a == null || parts == null) return false;
        return engine.filledParts(i.item(), a).stream().anyMatch(parts::contains);
    }

    /** The answer as the planner reads it: option labels instead of ids, a photo count for image fields. */
    String display(String id) {
        IndexedItem i = index.get(id);
        FilledItem a = answer(id);
        if (i == null || a == null || a.value() == null) return "";
        ChecklistItem item = i.item();
        Object v = a.value();
        return switch (item.type()) {
            case "Radio" -> engine.findPart(item, v).map(p -> p.displayLabel()).orElse(String.valueOf(v)).strip();
            case "Checkbox" -> v instanceof Collection<?> c
                    ? String.join(", ", c.stream().map(x -> engine.findPart(item, x).map(p -> p.displayLabel())
                    .orElse(String.valueOf(x))).toList())
                    : String.valueOf(v);
            case "Image" -> {
                int n = photos(id).size();
                yield n == 0 ? "" : n == 1 ? "1 photo" : n + " photos";
            }
            default -> v instanceof String s ? s.strip() : String.valueOf(v);
        };
    }

    /** Photo filenames attached to an image field, in slot order. */
    List<String> photos(String id) {
        IndexedItem i = index.get(id);
        FilledItem a = answer(id);
        Set<String> files = new LinkedHashSet<>();
        if (i == null || a == null || !(a.value() instanceof Map<?, ?> map)) return List.of();
        for (var part : i.item().safeParts()) {
            if (map.get(part.id()) instanceof Collection<?> c) c.forEach(f -> files.add(String.valueOf(f)));
        }
        return new ArrayList<>(files);
    }

    /** Photo filenames cited as evidence for a field. */
    List<String> evidencePhotos(String id) {
        FilledItem a = answer(id);
        if (a == null || a.evidence() == null) return List.of();
        return a.evidence().stream().filter(e -> "photo".equals(e.type()) && e.file() != null)
                .map(Evidence::file).distinct().toList();
    }

    /**
     * Where a filled answer comes from. A photo beats the conversation. Conversation answers count as the
     * customer's unless every cited passage was said by the consultant. Of those, only technical values that
     * nobody measured, photographed or confirmed are CUSTOMER ("reported by customer"), with the same rule as
     * the app; wishes and other customer statements are CONVERSATION.
     */
    Origin origin(String id) {
        FilledItem a = answer(id);
        if (a == null || a.evidence() == null || a.evidence().isEmpty()) return Origin.VISIT;
        if (reportedByCustomer(id)) return Origin.CUSTOMER;
        List<Evidence> evidence = a.evidence();
        if (evidence.stream().anyMatch(e -> "photo".equals(e.type()))) return Origin.PHOTO;
        List<Evidence> spoken = evidence.stream().filter(e -> e.segment() != null).toList();
        if (spoken.isEmpty()) return Origin.DOCUMENT;
        boolean consultant = spoken.stream().allMatch(e -> speaker(e.segment()) == Owner.CONSULTANT);
        return consultant ? Origin.CONSULTANT : Origin.CONVERSATION;
    }

    /**
     * Mirrors {@code Visit::customer_reported} in {@code frontend/src/customer_reported.rs}: a technical item,
     * not entered or confirmed by an operator, filled or waiting for review, with no photo in the field and
     * only spoken or written evidence that no staff member said and that is not a note on a photo.
     */
    boolean reportedByCustomer(String id) {
        FilledItem a = answer(id);
        if (a == null || a.evidence() == null || a.evidence().isEmpty()) return false;
        if (!reported.technical(id, title(id)) || overridden.contains(id)) return false;
        if (a.status() != FillStatus.FILLED && a.status() != FillStatus.NEEDS_HUMAN) return false;
        if (a.value() == null || display(id).isBlank() || !photos(id).isEmpty()) return false;
        return a.evidence().stream().allMatch(e -> {
            if ("photo".equals(e.type())) return false;
            if (e.file() != null && e.segment() == null) return !photoNotes.contains(e.file());
            if (e.segment() != null) return !staffSegment(e.segment());
            return true;
        });
    }

    /** A said value the app would mark: technical by label, and not said by staff. */
    boolean reportedByCustomer(String label, TranscriptSegment segment) {
        return reported.technical(null, label) && !staff(segment.speaker());
    }

    private boolean staffSegment(int segment) {
        return segment >= 0 && segment < transcript.size() && staff(transcript.get(segment).speaker());
    }

    /** Like the app: the speaker's name from the visit details, else the raw label, checked for a staff role. */
    private boolean staff(String rawSpeaker) {
        String shown = declaredSpeakers.getOrDefault(rawSpeaker, rawSpeaker);
        return reported.staff(shown);
    }

    /** A short pointer to the strongest evidence: a photo filename or the cited quote. */
    String evidence(String id) {
        FilledItem a = answer(id);
        if (a == null || a.evidence() == null) return null;
        return a.evidence().stream().filter(e -> "photo".equals(e.type()) && e.file() != null).map(Evidence::file)
                .findFirst()
                .or(() -> a.evidence().stream().map(Evidence::quote).filter(q -> q != null && !q.isBlank()).findFirst())
                .orElse(null);
    }

    Owner speaker(Integer segment) {
        if (segment == null || segment < 0 || segment >= transcript.size()) return null;
        return speakers.get(transcript.get(segment).speaker());
    }

    Owner speakerOf(TranscriptSegment segment) {
        return speakers.get(segment.speaker());
    }

    List<TranscriptSegment> transcript() {
        return transcript;
    }

    boolean knowsSpeakers() {
        return speakers.containsValue(Owner.CONSULTANT);
    }

    String title(String id) {
        return item(id).map(i -> i.item().title()).orElse(id);
    }

    static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
