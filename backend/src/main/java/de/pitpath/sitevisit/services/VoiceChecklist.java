package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.checklist.Trade;
import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.repositories.ItemOverrideRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.requests.FollowUpRequest;
import de.pitpath.sitevisit.requests.ItemReminder;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** All field selection and writes are scoped to one visit. Undo snapshots live only for the call. */
@Service
@RequiredArgsConstructor
public class VoiceChecklist {
    private final VisitRepository visits;
    private final VisitJson json;
    private final ChecklistTemplateService templates;
    private final ChecklistEngine engine;
    private final VisitChecklistState state;
    private final ItemOverrideRepository overrides;
    private final VisitFollowUpService followUp;
    private final VisitSourceService sources;

    public void note(UUID id, String quote) {
        sources.uploadDocument(id, "visit-note-" + UUID.randomUUID() + ".txt", quote, null, true);
    }

    public record Field(String id, String section, String label, String type, List<String> options,
                        boolean required, Object answer, String question) {}
    public record Brief(String customer, List<Field> fields, List<String> customerQuestions,
                        List<String> specialistChecks, List<ChecklistFlag> flags) {}
    public record Edit(String id, List<String> values, String quote) {}
    public record Previous(FilledItem answer, boolean locked, UUID turn, String original, ItemReminder reminder) {}
    public record Turn(UUID visit, UUID token, Map<String, Previous> previous, Map<String, FilledItem> hidden) {}
    public record Result(Turn undo, List<String> changed, List<String> skipped) {}

    // New template fields must be reviewed before a driver is asked to answer them from memory.
    private static final String SCAFFOLDING = "Can scaffolding be put up?";
    // Keep every debrief prompt paired with the exact field the answer can populate.
    private static final Map<String, String> SPOKEN_FIELDS = Map.ofEntries(
            Map.entry("Desired system size in kWp", "What system size did the customer want?"),
            Map.entry("Does the customer want smart energy management?", "Does the customer want smart energy management?"),
            Map.entry("When should the project be carried out?", "When would the customer like the work done?"),
            Map.entry("Competing offer received?", "Has the customer received another offer?"),
            Map.entry("Other customer wishes", "Did the customer have any other requests?"),
            Map.entry("Is the building listed (heritage protection)?", "Is the building listed?"),
            Map.entry("Ownership", "Does the customer own the building and live there?"),
            Map.entry(SCAFFOLDING, SCAFFOLDING),
            Map.entry("More information about the building", "Anything else to note about the building?"),
            Map.entry("How is hot water supplied?", "How is hot water supplied?"),
            Map.entry("Is there a solar thermal system?", "Is there a solar thermal system?"),
            Map.entry("More information about the hot water", "Anything else to note about the hot water supply?"),
            Map.entry("Anything else noticeable", "Anything else to note about access to the indoor unit?"),
            Map.entry("More information about the outdoor area", "Anything else to note about the outdoor area?"),
            Map.entry("Existing PV system (incl. balcony solar)", "Is there already a solar system, including balcony solar?"),
            Map.entry("Meter location", "Where is the meter?"),
            Map.entry("Property type", "What type of property is it?"));

    static boolean eligible(ChecklistItem item) {
        return item.title() != null && SPOKEN_FIELDS.containsKey(item.title())
                && Set.of("Freetext", "Radio", "Checkbox").contains(item.type());
    }

    private List<Field> fields(VisitEntity visit, Checklist template, FilledChecklist filled) {
        var hidden = engine.hiddenItemIds(template, filled);
        var scope = visit.getDetails() == null ? null : Trade.from(visit.getDetails().scope());
        var fields = new ArrayList<Field>();
        for (var index : engine.indexAllItems(template)) {
            var item = index.item();
            if (hidden.contains(item.id()) || !eligible(item)) continue;
            var trade = Trade.of(template.blocks().get(index.blockIndex()));
            if (trade == null) trade = Trade.from(index.segmentName());
            if (scope != null && trade != null && scope != trade) continue;
            var answer = filled.items().get(item.id());
            if (answer != null && answer.status() != FillStatus.MISSING && answer.status() != FillStatus.FILLED) continue;
            fields.add(new Field(item.id(), index.blockName() + " / " + index.segmentName(), item.title(), item.type(),
                    item.safeParts().stream().map(ChecklistPart::displayLabel).toList(), item.isRequiredFlag(),
                    answer == null ? null : answer.value(),
                    answer == null || answer.value() == null ? SPOKEN_FIELDS.get(item.title()) : null));
        }
        fields.sort(Comparator.comparing(Field::required).reversed());
        return fields;
    }

    @Transactional(readOnly = true)
    public Brief brief(UUID id) {
        var visit = visits.require(id);
        var template = templates.read(templates.get(visit.getChecklistTemplateId()));
        var filled = json.filled(visit.getFilledChecklistJson());
        var options = followUp.options(visit, template, filled);
        return new Brief(Objects.requireNonNullElse(visit.getCustomerName(), visit.getTitle()),
                fields(visit, template, filled),
                options.questions().stream().map(WhatsAppQuestions.Question::label).toList(),
                options.siteChecks().stream().map(WhatsAppQuestions.SiteCheck::label).toList(), filled.flags());
    }

    public String draft(UUID id, String language) {
        var visit = visits.require(id);
        var options = followUp.options(visit, templates.read(templates.get(visit.getChecklistTemplateId())),
                json.filled(visit.getFilledChecklistJson()));
        var ids = options.questions().stream().limit(5).map(WhatsAppQuestions.Question::id).toList();
        if (ids.isEmpty()) return "";
        return followUp.followUp(id, new FollowUpRequest(null, language, "whatsapp", ids, false)).message();
    }

    private static Object value(Field field, Edit edit) {
        // A route onto the roof does not establish that a scaffold will fit.
        // Accept an explicit statement or a direct answer to the scaffolding question.
        if (SCAFFOLDING.equals(field.label())) {
            String quote = normalize(edit.quote()).strip();
            if (!quote.matches(".*\\b(?:scaffold\\w*|gerüst\\p{L}*|geruest\\w*)\\b.*")
                    && !quote.matches("yes|no|ja|nein|yes we can|no we can t|ja das geht|nein das geht nicht"))
                return null;
        }
        List<String> values = edit.values();
        if (values == null || values.isEmpty() || values.stream().anyMatch(s -> s == null || s.isBlank() || s.length() > 1200)) return null;
        if ("Checkbox".equals(field.type())) return field.options().containsAll(values) ? values.stream().distinct().toList() : null;
        if (values.size() != 1) return null;
        return "Freetext".equals(field.type()) || field.options().contains(values.getFirst()) ? values.getFirst() : null;
    }

    private void write(ItemOverrideEntity row, UUID token, FilledItem item) {
        row.setVoiceTurn(token);
        row.setLocked(true);
        row.setValueJson(json.write(item.value()));
        row.setStatus(item.status().wire());
        row.setNote(item.note());
        row.setEvidenceJson(item.evidence() == null ? null : json.write(item.evidence()));
        overrides.save(row);
    }

    @Transactional
    public Result save(UUID id, List<Edit> edits, Set<UUID> ownTurns, Map<String, Object> approved,
                       String spoken) {
        var visit = visits.lock(id);
        var template = templates.read(templates.get(visit.getChecklistTemplateId()));
        var before = json.filled(visit.getFilledChecklistJson());
        var fields = fields(visit, template, before);
        var previous = new LinkedHashMap<String, Previous>();
        var changed = new ArrayList<String>();
        var skipped = new ArrayList<String>();
        var token = UUID.randomUUID();
        for (var edit : edits) {
            var field = fields.stream().filter(f -> f.id().equals(edit.id())).findFirst().orElse(null);
            if (field == null || previous.containsKey(edit.id()) || edit.quote() == null ||
                    edit.quote().isBlank() || edit.quote().length() > 480 || !containsQuote(spoken, edit.quote())) {
                skipped.add(edit.id());
                continue;
            }
            var row = overrides.findByVisitIdAndItemId(id, field.id()).orElseGet(ItemOverrideEntity::new);
            var prior = before.items().get(field.id());
            var value = value(field, edit);
            boolean ours = row.getVoiceTurn() != null && ownTurns.contains(row.getVoiceTurn());
            boolean replace = approved.containsKey(field.id()) && Objects.equals(approved.get(field.id()), field.answer());
            if (value == null || Objects.equals(value, field.answer()) ||
                    ((row.getId() != null || field.answer() != null) && !ours && !replace)) {
                skipped.add(field.label());
                continue;
            }
            var answer = new FilledItem(value, FillStatus.FILLED, null, null, "Voice answer · " + Instant.now() + "\n“" + edit.quote().strip() + "”");
            if (engine.validateFill(template, new FilledChecklist(Map.of(field.id(), answer), List.of()))
                    .stream().anyMatch(i -> "error".equals(i.level()))) {
                skipped.add(field.label());
                continue;
            }
            previous.put(field.id(), new Previous(prior, row.getId() != null, row.getVoiceTurn(), row.getOriginalItemJson(),
                    visit.reminders().get(field.id())));
            visit.remind(field.id(), null);
            if (row.getId() == null) {
                row.setVisitId(id);
                row.setItemId(field.id());
                row.setOriginalItemJson(json.write(prior));
            }
            write(row, token, answer);
            changed.add(field.label().replaceFirst("[?]$", "") + " · " + String.join(", ", edit.values()));
        }
        if (changed.isEmpty()) return new Result(null, changed, skipped);
        overrides.flush();
        var updated = state.apply(template, before, state.locked(id));
        if (!updated.items().keySet().containsAll(previous.keySet())) {
            throw new IllegalArgumentException("The answers would hide one another. Ask separately.");
        }
        var hidden = new HashMap<>(before.items());
        hidden.keySet().removeAll(updated.items().keySet());
        visit.setFilledChecklistJson(json.write(updated));
        return new Result(new Turn(id, token, previous, hidden), changed, skipped);
    }

    static boolean containsQuote(String spoken, String quote) {
        return normalize(spoken).contains(" " + normalize(quote).strip() + " ") && !normalize(quote).isBlank();
    }

    private static String normalize(String s) {
        return " " + s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip() + " ";
    }

    @Transactional
    public Result undo(Turn turn) {
        var visit = visits.lock(turn.visit());
        var template = templates.read(templates.get(visit.getChecklistTemplateId()));
        var current = json.filled(visit.getFilledChecklistJson());
        var items = new LinkedHashMap<>(current.items());
        var changed = new ArrayList<String>();
        var skipped = new ArrayList<String>();
        var fields = engine.indexById(template);
        var retired = visit.photoLinks();
        turn.previous().forEach((key, prior) -> {
            var row = overrides.findByVisitIdAndItemId(turn.visit(), key).orElse(null);
            var field = fields.get(key).item();
            String label = field.title();
            boolean image = "Image".equals(field.type());
            var answer = PhotoRemovalService.forUndo(prior.answer(), image, retired);
            var original = json.read(prior.original(), FilledItem.class);
            var restored = PhotoRemovalService.forUndo(original, image, retired);
            if (row == null || !turn.token().equals(row.getVoiceTurn())
                    || (prior.answer() != null && answer == null) || (original != null && restored == null)) {
                skipped.add(label);
                return;
            }
            if (prior.reminder() != null && !visit.reminders().containsKey(key)) {
                var reminder = prior.reminder();
                var photo = reminder.photo();
                if (photo != null) photo = visit.photoLinks().getOrDefault(photo, photo);
                if (photo == null || !photo.isEmpty()) visit.remind(key, new ItemReminder(reminder.reason(), photo));
            }
            if (prior.locked()) {
                row.setOriginalItemJson(restored == null ? null : json.write(restored));
                write(row, prior.turn(), answer);
            } else overrides.delete(row);
            if (answer == null) items.remove(key);
            else items.put(key, answer);
            changed.add(label.replaceFirst("[?]$", "") + " restored to " +
                    (prior.answer() == null || prior.answer().value() == null ? "unanswered" : prior.answer().value()));
        });
        if (!changed.isEmpty()) {
            overrides.flush();
            turn.hidden().forEach((key, item) -> {
                boolean image = fields.containsKey(key) && "Image".equals(fields.get(key).item().type());
                var answer = PhotoRemovalService.forUndo(item, image, retired);
                if (answer != null) items.putIfAbsent(key, answer);
            });
            var restored = state.apply(template, new FilledChecklist(items, current.flags()), state.locked(turn.visit()));
            visit.setFilledChecklistJson(json.write(restored));
        }
        return new Result(null, changed, skipped);
    }
}
