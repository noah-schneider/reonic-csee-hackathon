package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import java.util.*;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DeterministicVerifier {

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern IDENTIFIER = Pattern.compile("(?iu)\\b(?=[a-z0-9]{6,}\\b)(?=[a-z0-9]*[0-9])[a-z0-9]+\\b");
    private final ChecklistEngine engine;
    private final PipelineProperties properties;

    public record Result(FilledChecklist checklist, VerificationReport report) {}

    public Result verify(FilledChecklist proposed, SynthesisContext context, List<PhotoInput> photos,
                         ChecklistSynthesizer synthesizer, TraceContext trace) {
        var audit = new Audit();
        Set<String> filenames = new HashSet<>();
        photos.forEach(photo -> filenames.add(photo.filename()));
        Map<String, FilledItem> items = new LinkedHashMap<>();
        List<ChecklistFlag> flags = new ArrayList<>(orEmpty(proposed.flags()));
        Map<String, FilledItem> proposedItems = proposed.items() == null ? Map.of() : proposed.items();
        var index = engine.indexById(context.checklist());
        proposedItems.keySet().stream().filter(id -> !index.containsKey(id) || !index.get(id).item().isFillable())
                .forEach(id -> audit.notes.add(id + ": Removed an item the pipeline cannot fill."));
        for (IndexedItem indexed : index.values()) {
            ChecklistItem item = indexed.item();
            String id = item.id();
            if (!item.isFillable() || engine.hiddenItemIds(context.checklist(), new FilledChecklist(items, flags)).contains(id)) {
                if (item.isFillable() && proposedItems.containsKey(id)) audit.notes.add(id + ": Hidden by checklist conditions.");
                continue;
            }

            FilledItem locked = context.lockedOverrides().get(id);
            if (locked != null) {
                items.put(id, locked);
                continue;
            }
            if (!proposedItems.containsKey(id)) continue;
            FilledItem candidate = proposedItems.get(id);
            FilledItem verified = candidate == null ? null : normalize(item, candidate, context, filenames, audit);
            List<String> errors = errors(context, id, verified);
            if (!errors.isEmpty() && properties.enableAutoRepair()) {
                try {
                    FilledItem repaired = synthesizer.repairItem(item, verified, errors, context, trace);
                    if (repaired != null) {
                        verified = normalize(item, repaired, context, filenames, audit);
                        errors = errors(context, id, verified);
                        if (errors.isEmpty()) audit.repaired++;
                    }
                } catch (RuntimeException ex) {
                    audit.notes.add(id + ": Repair request failed (" + ex.getClass().getSimpleName() + ").");
                }
            }
            if (!errors.isEmpty()) {
                String note = "Please check this answer. " + String.join(". ", errors);
                audit.notes.add(id + ": " + note);
                audit.downgraded++;
                verified = new FilledItem(null, FillStatus.NEEDS_HUMAN, null,
                        verified == null ? List.of() : verified.evidence(), note);
            }
            FilledItem grounded = resolveOcrConflict(item, verified, context, filenames, flags, audit);
            items.put(id, grounded);
        }
        FilledChecklist checklist = new FilledChecklist(Collections.unmodifiableMap(items), List.copyOf(flags));
        List<ValidationIssue> issues = engine.validateFill(context.checklist(), checklist);
        return new Result(checklist, new VerificationReport(issues.stream().noneMatch(DeterministicVerifier::isError),
                audit.verifiedQuotes, audit.repairedQuotes, audit.droppedQuotes, audit.repaired, audit.downgraded,
                List.copyOf(audit.notes), List.copyOf(issues)));
    }

    private List<String> errors(SynthesisContext context, String id, FilledItem item) {
        return engine.validateFill(context.checklist(), new FilledChecklist(Collections.singletonMap(id, item), List.of()))
                .stream().filter(DeterministicVerifier::isError).map(ValidationIssue::message).toList();
    }

    private FilledItem normalize(ChecklistItem item, FilledItem fill, SynthesisContext context,
                                 Set<String> filenames, Audit audit) {
        Object value = switch (item.type()) {
            case "Radio" -> canonicalChoice(item, fill.value());
            case "Checkbox" -> fill.value() instanceof Collection<?> values
                    ? values.stream().map(choice -> canonicalChoice(item, choice)).distinct().toList() : fill.value();
            case "Image" -> fill.value() instanceof Map<?, ?> slots ? imageSlots(item, slots, filenames) : fill.value();
            default -> fill.value();
        };
        Set<Evidence> evidence = new LinkedHashSet<>();
        for (Evidence citation : orEmpty(fill.evidence())) {
            if (citation == null) continue;
            if ("photo".equals(citation.type()) && filenames.contains(citation.file())) {
                evidence.add(Evidence.photo(citation.file()));
            } else if ("transcript".equals(citation.type())) {
                Evidence actual = verifyQuote(citation, context);
                if (actual == null) {
                    audit.droppedQuotes++;
                    audit.notes.add(item.id() + ": Removed a quote that could not be located in its source.");
                } else {
                    if (actual.equals(citation)) audit.verifiedQuotes++;
                    else audit.repairedQuotes++;
                    evidence.add(actual);
                }
            }
        }
        FillStatus status = fill.status();
        if ("Image".equals(item.type()) && value instanceof Map<?, ?> slots) {
            slots.values().stream().filter(Collection.class::isInstance)
                    .map(v -> (Collection<?>) v).flatMap(Collection::stream)
                    .filter(String.class::isInstance).map(String.class::cast)
                    .filter(filenames::contains).map(Evidence::photo).forEach(evidence::add);
            if (slots.isEmpty() && status == FillStatus.FILLED) status = FillStatus.MISSING;
        }
        return new FilledItem(value, status, fill.confidence(), List.copyOf(evidence), fill.note());
    }

    private Object canonicalChoice(ChecklistItem item, Object value) {
        return value instanceof String ? engine.findPart(item, value).<Object>map(ChecklistPart::id).orElse(value) : value;
    }

    private Map<String, Object> imageSlots(ChecklistItem item, Map<?, ?> slots, Set<String> filenames) {
        Map<String, Object> kept = new LinkedHashMap<>();
        for (ChecklistPart part : item.safeParts()) {
            Object value = slots.get(part.id());
            if (value instanceof Collection<?> files) {
                List<String> present = files.stream().filter(String.class::isInstance).map(String.class::cast)
                        .filter(filenames::contains).distinct().limit(part.maxAttachments()).toList();
                if (!present.isEmpty()) kept.put(part.id(), present);
            } else if (slots.containsKey(part.id())) {
                kept.put(part.id(), value);
            }
        }
        return kept;
    }

    private Evidence verifyQuote(Evidence evidence, SynthesisContext context) {
        String quote = evidence.quote();
        if (quote == null || quote.isBlank()) return null;
        if (evidence.file() != null) {
            return context.extraDocuments().stream().filter(doc -> doc.filename().equals(evidence.file()))
                    .map(doc -> verbatim(doc.text(), quote)).filter(Objects::nonNull).findFirst()
                    .map(actual -> Evidence.extra(evidence.file(), actual)).orElse(null);
        }
        List<TranscriptSegment> segments = context.transcript() == null ? List.of() : context.transcript().safeSegments();
        Integer cited = evidence.segment();
        if (cited == null || cited < -2 || cited > segments.size() + 1) return null;
        List<Integer> nearby = List.of(cited, cited - 1, cited + 1, cited - 2, cited + 2).stream()
                .filter(i -> i >= 0 && i < segments.size()).toList();
        for (int i : nearby) {
            String text = segments.get(i).text();
            if (text != null && text.contains(quote)) return Evidence.transcript(i, quote);
            if (i == cited) {
                String actual = verbatim(text, quote);
                if (actual != null) return Evidence.transcript(i, actual);
            }
        }
        for (int i : nearby) {
            String actual = verbatim(segments.get(i).text(), quote);
            if (actual != null) return Evidence.transcript(i, actual);
        }
        return null;
    }

    private static String verbatim(String text, String quote) {
        if (text == null) return null;
        if (text.contains(quote)) return quote;
        List<String> words = tokens(quote);
        if (words.isEmpty()) return null;
        List<MatchResult> source = WORD.matcher(text).results().toList();
        for (int start = 0; start + words.size() <= source.size(); start++) {
            int matched = 0;
            while (matched < words.size() && words.get(matched).equalsIgnoreCase(source.get(start + matched).group())) {
                matched++;
            }
            if (matched == words.size()) {
                return text.substring(source.get(start).start(), source.get(start + matched - 1).end());
            }
        }
        return null;
    }

    private FilledItem resolveOcrConflict(ChecklistItem item, FilledItem fill, SynthesisContext context,
                                          Set<String> filenames, List<ChecklistFlag> flags, Audit audit) {
        if (!"Freetext".equals(item.type()) || fill.status() == FillStatus.NOT_APPLICABLE) return fill;
        String field = normalizeLabel(item.title());
        List<OcrMatch> readings = orEmpty(context.imageResult().observations()).stream()
                .filter(photo -> filenames.contains(photo.filename()) && photo.usable() && !photo.distractor())
                .filter(photo -> photo.pixelStats() == null || !photo.pixelStats().likelyBlurry())
                .flatMap(photo -> orEmpty(photo.ocrReadings()).stream()
                        .filter(reading -> reading.legible() && reading.value() != null && !reading.value().isBlank())
                        .filter(reading -> sameField(field, normalizeLabel(reading.field())))
                        .map(reading -> new OcrMatch(photo.filename(), reading)))
                .sorted(Comparator.<OcrMatch>comparingDouble(match -> match.reading().confidence()).reversed())
                .toList();
        if (readings.isEmpty()) return fill;
        List<Evidence> evidence = new ArrayList<>(orEmpty(fill.evidence()));
        Set<String> citedPhotos = new HashSet<>();
        evidence.stream().filter(citation -> "photo".equals(citation.type())).map(Evidence::file).forEach(citedPhotos::add);
        OcrMatch chosen = readings.stream().filter(match -> citedPhotos.contains(match.file())).findFirst().orElse(readings.getFirst());
        String photoValue = chosen.reading().value();
        if (readings.stream().anyMatch(match -> !sameValue(photoValue, match.reading().value()))
                && !citedPhotos.contains(chosen.file())) return fill;

        for (TextClaim claim : orEmpty(context.textResult().claims())) {
            if (claim.supersededByLaterStatement() || !sameField(field, normalizeLabel(claim.topic()))) continue;
            if (claim.quote() == null) continue;
            Evidence citation = verifyQuote(new Evidence("transcript", claim.file(), claim.segment(), claim.quote()), context);
            if (citation != null && !evidence.contains(citation)) evidence.add(citation);
        }
        boolean conflict = evidence.stream()
                .filter(citation -> "transcript".equals(citation.type()) && citation.segment() != null)
                .anyMatch(citation -> contradicts(field, fill.value(), photoValue, citation.quote()));
        if (!conflict) return fill;
        Evidence photoCitation = Evidence.photo(chosen.file());
        if (!evidence.contains(photoCitation)) evidence.add(0, photoCitation);
        String note = item.title() + " differs between the photo and the conversation. The value comes from the photo.";
        ChecklistFlag flag = new ChecklistFlag("medium", note);
        if (!flags.contains(flag)) flags.add(flag);
        audit.notes.add(item.id() + ": " + note);
        return new FilledItem(photoValue, FillStatus.CONFLICT, chosen.reading().confidence(), List.copyOf(evidence), note);
    }

    private static boolean contradicts(String field, Object spoken, String photo, String quote) {
        if (sameValue(photo, quote) || verbatim(quote, photo) != null) return false;
        if (spoken instanceof String value && !sameValue(value, photo) && !value.isBlank()
                && verbatim(quote, value) != null) return true;
        if (!field.equals("meter number") || !photo.matches("(?i)[a-z0-9 -]*[0-9][a-z0-9 -]*")) return false;
        String subject = normalizeLabel(quote);
        if (!subject.contains("meter") && !subject.contains("zähler")) return false;
        List<String> identifiers = IDENTIFIER.matcher(quote).results().map(MatchResult::group).distinct().toList();
        return identifiers.size() == 1 && !sameValue(identifiers.getFirst(), photo);
    }

    private static boolean sameField(String a, String b) {
        return !a.isEmpty() && (a.equals(b) || (a.equals("meter number") && Set.of("meter serial", "meter serial number",
                "meter id", "electricity meter number", "zahlernummer", "zählernummer", "zähler nummer").contains(b)));
    }

    private static String normalizeLabel(String value) {
        return value == null ? "" : String.join(" ", tokens(value)).toLowerCase(Locale.ROOT);
    }

    private static boolean sameValue(String a, String b) {
        return String.join("", tokens(a)).equalsIgnoreCase(String.join("", tokens(b)));
    }

    private static List<String> tokens(String value) {
        return WORD.matcher(value).results().map(MatchResult::group).toList();
    }

    private static boolean isError(ValidationIssue issue) {
        return "error".equals(issue.level());
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    private record OcrMatch(String file, OcrReading reading) {}

    private static final class Audit {
        private int verifiedQuotes;
        private int repairedQuotes;
        private int droppedQuotes;
        private int repaired;
        private int downgraded;
        private final List<String> notes = new ArrayList<>();
    }
}
