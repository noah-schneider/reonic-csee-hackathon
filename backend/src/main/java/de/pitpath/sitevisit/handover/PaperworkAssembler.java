package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.handover.HandoverModels.EntryStatus;
import de.pitpath.sitevisit.handover.HandoverModels.Origin;
import de.pitpath.sitevisit.handover.HandoverModels.Owner;
import de.pitpath.sitevisit.handover.HandoverModels.Paperwork;
import de.pitpath.sitevisit.handover.HandoverModels.PaperworkBlock;
import de.pitpath.sitevisit.handover.HandoverModels.PaperworkEntry;
import de.pitpath.sitevisit.handover.HandoverModels.PaperworkGroup;
import de.pitpath.sitevisit.pipeline.PipelineModels.OcrReading;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.services.CustomerGreeting;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns the paperwork rules into to-do lists and prefilled form fields for one visit. A field is only filled from
 * the checklist, a legible photo reading or a quoted statement. Everything else stays missing.
 */
final class PaperworkAssembler {

    private static final List<String> PHASES = List.of("now", "before", "after");

    static final String PV_SIZE = "6c27d96c-a094-4a04-a792-66b929c22029";
    private static final Pattern FUSE_FIELD = Pattern.compile(
            "main fuse|hauptsicherung|fuse|sicherung|sls|main switch|hauptschalter", Pattern.CASE_INSENSITIVE);
    private static final Pattern AMPS = Pattern.compile("\\b(\\d{2,3})\\s?(a|amps?|ampere)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FUSE_WORD = Pattern.compile("main fuse|hauptsicherung|\\bfuse\\b|sicherung", Pattern.CASE_INSENSITIVE);

    private final PaperworkRules rules;

    PaperworkAssembler(PaperworkRules rules) {
        this.rules = rules;
    }

    Paperwork assemble(Answers answers, HandoverInput in) {
        List<PaperworkBlock> blocks = new ArrayList<>();
        Map<String, List<String>> forCustomer = new LinkedHashMap<>();
        for (String phase : PHASES) forCustomer.put(phase, new ArrayList<>());
        for (PaperworkRules.Block block : rules.blocks()) {
            if (!block.appliesTo(answers.scope)) continue;
            List<PaperworkGroup> groups = new ArrayList<>();
            for (PaperworkRules.Group group : block.groups()) {
                List<PaperworkEntry> entries = new ArrayList<>();
                for (PaperworkRules.Entry rule : group.entries()) {
                    if (!rule.appliesTo(answers.scope)) continue;
                    PaperworkEntry entry = entry(rule, answers, in);
                    entries.add(entry);
                    boolean open = entry.status() == EntryStatus.MISSING
                            || entry.status() == EntryStatus.CHECK && entry.value() == null && !"now".equals(rule.phase());
                    if (rule.customer() && rule.de() != null && open && forCustomer.containsKey(rule.phase())
                            && !forCustomer.get(rule.phase()).contains(rule.de())) {
                        forCustomer.get(rule.phase()).add(rule.de());
                    }
                }
                if (!entries.isEmpty()) groups.add(new PaperworkGroup(group.title(), List.copyOf(entries)));
            }
            blocks.add(new PaperworkBlock(block.id(), block.title(), block.summary(),
                    block.sources() == null ? List.of() : block.sources(), List.copyOf(groups)));
        }
        String note = rules.needsFinalCheck() ? rules.note() + " Needs a final check." : rules.note();
        boolean grant = blocks.stream().anyMatch(b -> "kfw458".equals(b.id()));
        return new Paperwork(rules.asOf(), note, List.copyOf(blocks), customerMessage(in.customerName(), grant, forCustomer));
    }

    private PaperworkEntry entry(PaperworkRules.Entry rule, Answers answers, HandoverInput in) {
        Value value = rule.check() != null ? check(rule.check(), answers)
                : rule.field() != null ? field(rule.field(), answers, in)
                : Value.missing(null);
        String detail = value.detail != null ? value.detail : rule.detail();
        return new PaperworkEntry(rule.id(), rule.label(), value.text, value.status, detail, rule.customer(), value.origin);
    }

    /** A value with its status. origin is set when the value came from the visit. */
    private record Value(String text, EntryStatus status, String detail, Origin origin) {
        static Value missing(String detail) {
            return new Value(null, EntryStatus.MISSING, detail, null);
        }
    }

    private static Value check(PaperworkRules.Check check, Answers answers) {
        if (check.photos() != null) {
            List<String> files = check.photos().stream().flatMap(id -> answers.photos(id).stream()).distinct().toList();
            return files.isEmpty() ? Value.missing("No photo yet")
                    : new Value(files.size() == 1 ? "1 photo" : files.size() + " photos", EntryStatus.DONE, null, Origin.PHOTO);
        }
        Optional<String> id = answers.firstFilled(check.items());
        if (id.isEmpty()) return Value.missing("Not recorded during the visit");
        String text = answers.display(id.get());
        Origin origin = answers.origin(id.get());
        return answers.hasPart(id.get(), check.parts())
                ? new Value(text, EntryStatus.DONE, null, origin)
                : new Value(text, EntryStatus.CHECK, "Check eligibility", origin);
    }

    private static Value field(PaperworkRules.Field field, Answers answers, HandoverInput in) {
        if (field.visit() != null) {
            String text = switch (field.visit()) {
                case "customerName" -> in.customerName();
                case "address" -> in.address();
                default -> null;
            };
            return text == null || text.isBlank() ? Value.missing("Not in the visit details")
                    : new Value(text.strip(), EntryStatus.DONE, null, Origin.VISIT);
        }
        if (field.items() != null) return items(field, answers);
        if (field.reading() != null) return reading(field, answers, in);
        if (field.photos() != null) {
            List<String> files = field.photos().stream().flatMap(id -> answers.photos(id).stream()).distinct().toList();
            return files.isEmpty() ? Value.missing("No copy yet")
                    : new Value(String.join(", ", files), EntryStatus.DONE, null, Origin.PHOTO);
        }
        if (field.fuse()) return fuse(answers, in);
        if (field.planned() != null) return planned(field.planned(), answers);
        return Value.missing("From planning");
    }

    private static Value items(PaperworkRules.Field field, Answers answers) {
        Optional<String> filled = answers.firstFilled(field.items());
        if (filled.isEmpty()) {
            Optional<String> open = answers.firstVisible(field.items());
            FillStatus status = open.map(answers::status).orElse(null);
            if (status == FillStatus.CONFLICT || status == FillStatus.NEEDS_HUMAN) {
                FilledItem a = answers.answer(open.get());
                return new Value(answers.display(open.get()).isBlank() ? null : answers.display(open.get()),
                        EntryStatus.CHECK, a.note(), null);
            }
            return Value.missing("Not recorded during the visit");
        }
        String id = filled.get();
        String text = answers.display(id);
        if (field.details() != null) {
            String extra = answers.firstFilled(field.details()).map(answers::display).orElse(null);
            if (extra != null) text += ": " + extra;
            Optional<String> openDetail = field.details().stream()
                    .filter(d -> answers.status(d) == FillStatus.CONFLICT || answers.status(d) == FillStatus.NEEDS_HUMAN)
                    .findFirst();
            if (openDetail.isPresent()) {
                return new Value(text, EntryStatus.CHECK, answers.answer(openDetail.get()).note(), answers.origin(id));
            }
        }
        return new Value(text, EntryStatus.DONE, null, answers.origin(id));
    }

    /** Uses a legible OCR reading from the field's photos. A photo without a legible reading needs a look. */
    private static Value reading(PaperworkRules.Field field, Answers answers, HandoverInput in) {
        Pattern match = Pattern.compile(field.match() == null ? "." : field.match(), Pattern.CASE_INSENSITIVE);
        Map<String, HandoverInput.Photo> byName = in.photos().stream()
                .collect(Collectors.toMap(HandoverInput.Photo::filename, Function.identity(), (a, b) -> a));
        Set<String> files = new LinkedHashSet<>();
        field.reading().forEach(id -> files.addAll(answers.photos(id)));
        for (String file : files) {
            HandoverInput.Photo photo = byName.get(file);
            PhotoObservation o = photo == null ? null : photo.observation();
            if (o == null || o.ocrReadings() == null) continue;
            for (OcrReading r : o.ocrReadings()) {
                if (r.legible() && r.value() != null && !r.value().isBlank() && r.field() != null
                        && match.matcher(r.field()).find()) {
                    return new Value(r.value().strip(), EntryStatus.DONE, "Read from photo " + file, Origin.PHOTO);
                }
            }
        }
        if (!files.isEmpty()) {
            return new Value(null, EntryStatus.CHECK, "Read it from photo " + files.iterator().next(), Origin.PHOTO);
        }
        return Value.missing("No meter photo yet");
    }

    /** The main fuse rating from a legible photo reading, otherwise from a quoted statement. */
    private static Value fuse(Answers answers, HandoverInput in) {
        for (HandoverInput.Photo photo : in.photos()) {
            PhotoObservation o = photo.observation();
            if (o == null || o.ocrReadings() == null) continue;
            for (OcrReading r : o.ocrReadings()) {
                if (!r.legible() || r.field() == null || r.value() == null || !FUSE_FIELD.matcher(r.field()).find()) continue;
                Matcher amps = AMPS.matcher(r.value());
                if (amps.find()) {
                    return new Value(amps.group(1) + " A", EntryStatus.DONE, "Read from photo " + photo.filename(), Origin.PHOTO);
                }
            }
        }
        for (TranscriptSegment segment : answers.transcript()) {
            String text = segment.text() == null ? "" : segment.text();
            Matcher amps = AMPS.matcher(text);
            if (FUSE_WORD.matcher(text).find() && amps.find()) {
                Owner speaker = answers.speakerOf(segment);
                Origin origin = speaker == Owner.CONSULTANT ? Origin.CONSULTANT
                        : answers.reportedByCustomer("Main fuse", segment) ? Origin.CUSTOMER : Origin.CONVERSATION;
                return new Value(amps.group(1) + " A", EntryStatus.CHECK, "“" + text.strip() + "”", origin);
            }
        }
        return Value.missing("Not seen or mentioned. Photo the main fuse");
    }

    private static Value planned(String device, Answers answers) {
        if ("pv".equals(device)) {
            if (!answers.isFilled(PV_SIZE)) return Value.missing("Size from planning");
            return new Value(answers.display(PV_SIZE), EntryStatus.CHECK, "Customer wish. Final size from planning",
                    answers.origin(PV_SIZE));
        }
        return Value.missing("Output from the heat load calculation");
    }

    /** German message listing what the customer still has to send or do. Formal address, like other customer drafts. */
    static String customerMessage(String customerName, boolean grant, Map<String, List<String>> open) {
        StringBuilder text = new StringBuilder(CustomerGreeting.of(customerName, true)).append(", vielen Dank für den Termin.");
        if (open.values().stream().allMatch(List::isEmpty)) {
            return text.append(" Für die Anmeldung brauchen wir im Moment keine weiteren Unterlagen von Ihnen.").toString();
        }
        List<String> now = open.getOrDefault("now", List.of());
        if (!now.isEmpty()) {
            text.append(grant ? " Für die Netzanmeldung und die Förderung brauchen wir noch:"
                    : " Für die Netzanmeldung brauchen wir noch:");
            now.forEach(line -> text.append("\n• ").append(line));
        }
        List<String> before = open.getOrDefault("before", List.of());
        if (!before.isEmpty()) {
            text.append(now.isEmpty() ? "\n" : "\n\n").append("Für die KfW-Heizungsförderung (Programm 458), bitte selbst erledigen:");
            before.forEach(line -> text.append("\n• ").append(line));
        }
        List<String> after = open.getOrDefault("after", List.of());
        if (!after.isEmpty()) {
            text.append("\n\nNach Abschluss der Arbeiten laden Sie in „Meine KfW“ hoch:");
            after.forEach(line -> text.append("\n• ").append(line));
        }
        return text.append("\n\nSchicken Sie uns die Unterlagen gern per E-Mail oder hier per WhatsApp. Vielen Dank!").toString();
    }
}
