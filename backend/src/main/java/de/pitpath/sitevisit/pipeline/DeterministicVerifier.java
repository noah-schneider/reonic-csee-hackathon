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
    // Strip only a separated, explicit number label. The prefix of a serial can itself be letters.
    private static final Pattern NUMBER_LABEL = Pattern.compile("(?iu)^(?:nr|no|number|nummer)(?:\\.\\h*:?\\h*|:\\h*|\\h+)");
    private static final Pattern IDENTIFIER = Pattern.compile("(?iu)\\b(?=[a-z0-9]{6,}\\b)(?=[a-z0-9]*[0-9])[a-z0-9]+\\b");
    private final ChecklistEngine engine;
    private final PipelineProperties properties;

    public record Result(FilledChecklist checklist, VerificationReport report) {}

    public Result verify(FilledChecklist draft, SynthesisContext context, List<PhotoInput> photos,
                         ChecklistSynthesizer synthesizer, TraceContext trace) {
        var proposed = synthesizer.reviewConflicts(draft, context, trace).orElse(draft);
        var audit = new Audit();
        Set<String> filenames = new HashSet<>();
        photos.forEach(photo -> filenames.add(photo.filename()));
        Map<String, FilledItem> items = new LinkedHashMap<>();
        List<ChecklistFlag> flags = new ArrayList<>(orEmpty(proposed.flags()));
        Map<String, FilledItem> proposedItems = proposed.items() == null ? Map.of() : proposed.items();
        context.checkCurrent();
        Map<String, FilledItem> visual = synthesizer.reviewPhotos(proposed, context, photos, trace);
        if (!visual.isEmpty()) audit.notes.add("Reviewed " + visual.size() + " fields against the visit photos.");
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
            if (!proposedItems.containsKey(id) && !visual.containsKey(id)) continue;
            FilledItem candidate = visual.getOrDefault(id, proposedItems.get(id));
            FilledItem verified = candidate == null ? null : normalize(item, candidate, context, filenames, audit);
            List<String> errors = errors(context, id, verified);
            if (!errors.isEmpty() && properties.enableAutoRepair()) {
                context.checkCurrent();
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
            items.put(id, checkSource(item, grounded, context, audit));
        }
        // The dedicated photo pass owns placement and quality. Review only the remaining claims.
        Map<String, FilledItem> remaining = new LinkedHashMap<>(items);
        remaining.keySet().removeAll(visual.keySet());
        var originals = originalAnswers(draft, proposedItems, remaining, context, filenames, index);
        FilledChecklist candidate = new FilledChecklist(Map.copyOf(remaining), List.copyOf(flags));
        context.checkCurrent();
        var review = synthesizer.review(candidate, originals, context, trace);
        if (review.isPresent()) {
            var decisions = review.get();
            Set<String> dismissed = new HashSet<>();
            items.replaceAll((id, answer) -> {
                if (context.lockedOverrides().containsKey(id) || visual.containsKey(id)) return answer;
                boolean disputed = answer.status() == FillStatus.CONFLICT;
                boolean confirmed = disputed && decisions.confirmedConflicts().contains(id);
                if (disputed && !confirmed && answer.note() != null) {
                    dismissed.add(answer.note());
                    audit.notes.add(id + ": Dismissed proposed disagreement. " + answer.note());
                }
                var accepted = decisions.supportedOptions().get(id);
                var original = draft.items().get(id);
                if (answer.status() == FillStatus.NEEDS_HUMAN && original != null
                        && original.status() == FillStatus.NEEDS_HUMAN && Objects.equals(original.value(), answer.value())
                        && decisions.absentEvidence().contains(id) && !decisions.supportedItems().contains(id)
                        && (accepted == null || accepted.isEmpty())) {
                    audit.notes.add(id + ": Context only. No answer or specific ambiguity to review.");
                    return new FilledItem(null, FillStatus.MISSING, null, answer.evidence(), "No answer documented.");
                }
                if (accepted != null && answer.value() instanceof Collection<?> proposedChoices) {
                    var kept = proposedChoices.stream().filter(accepted::contains).toList();
                    if (kept.size() == proposedChoices.size() && (!disputed || confirmed)) return answer;
                    audit.downgraded++;
                    audit.notes.add(id + ": Retained " + kept.size() + " of " + proposedChoices.size()
                            + " options. Disagreement confirmed: " + confirmed + ".");
                    String note = confirmed ? answer.note()
                            : "Check the remaining choices against the original sources.";
                    return new FilledItem(kept.isEmpty() ? null : kept,
                            confirmed ? FillStatus.CONFLICT : FillStatus.NEEDS_HUMAN, null, answer.evidence(), note);
                }
                if (disputed) {
                    if (!confirmed) {
                        if (originals.containsKey(id) && decisions.supportedOriginals().contains(id)) {
                            audit.notes.add(id + ": Retained the independently supported original answer.");
                            return originals.get(id);
                        }
                        return reject(id, answer, "The sources do not establish a disagreement on this field.", audit);
                    }
                    if (answer.value() != null && !decisions.supportedItems().contains(id)) {
                        audit.downgraded++;
                        audit.notes.add(id + ": Confirmed the disagreement but withheld an unsupported resolution.");
                        return new FilledItem(null, FillStatus.CONFLICT, null, answer.evidence(),
                                "The sources disagree. Check both before choosing a value.");
                    }
                }
                if (!claimsValue(answer) || decisions.supportedItems().contains(id)) return answer;
                var premise = context.audit().premiseNote(id);
                String reason = "The cited sources do not establish this answer.";
                return reject(id, answer, premise == null ? reason : reason + " " + premise, audit);
            });
            items.values().stream().filter(a -> a.status() == FillStatus.CONFLICT)
                    .forEach(a -> dismissed.remove(a.note()));
            for (int i = flags.size() - 1; i >= 0; i--) {
                if (!decisions.retainedFlags().contains(i) || dismissed.contains(flags.get(i).text())) {
                    flags.remove(i);
                    audit.notes.add("Removed unsupported or duplicate flag at index " + i + ".");
                }
            }
            // Removing a choice may hide its dependants. Re-evaluate the whole chain in display order.
            items.keySet().removeAll(engine.hiddenItemIds(context.checklist(), new FilledChecklist(items, flags)));
        }
        audit.notes.addAll(context.audit().notes(items));
        // A conflict added after block synthesis should not be buried below routine reminders.
        Set<String> disagreements = new HashSet<>();
        items.values().stream().filter(a -> a.status() == FillStatus.CONFLICT && a.note() != null)
                .forEach(a -> disagreements.add(a.note()));
        flags.sort(Comparator.comparingInt(ChecklistFlag::severityOrder)
                .thenComparing(flag -> !disagreements.contains(flag.text())));
        FilledChecklist checklist = new FilledChecklist(Collections.unmodifiableMap(items), List.copyOf(flags));
        List<ValidationIssue> issues = engine.validateFill(context.checklist(), checklist);
        return new Result(checklist, new VerificationReport(issues.stream().noneMatch(DeterministicVerifier::isError),
                audit.verifiedQuotes, audit.repairedQuotes, audit.droppedQuotes, audit.repaired, audit.downgraded,
                List.copyOf(audit.notes), List.copyOf(issues)));
    }

    /**
     * Verify the original as an alternative when a review proposes a dispute without a new answer.
     * The reviewer sees the actual value and its own citations. The working checklist stays unchanged
     * so confirming the dispute cannot turn the alternative into an authorized resolution.
     */
    private Map<String, FilledItem> originalAnswers(FilledChecklist draft, Map<String, FilledItem> proposals,
            Map<String, FilledItem> review, SynthesisContext context, Set<String> filenames,
            Map<String, IndexedItem> index) {
        Map<String, FilledItem> alternatives = new HashMap<>();
        if (draft.items() == null) return Map.of();
        review.forEach((id, disputed) -> {
            if (disputed.status() != FillStatus.CONFLICT || context.lockedOverrides().containsKey(id)) return;
            var original = draft.items().get(id);
            var proposal = proposals.get(id);
            if (original == null || original.status() != FillStatus.FILLED || original.value() == null
                    || proposal == null || proposal.status() != FillStatus.CONFLICT) return;
            var item = index.get(id).item();
            if (!"Radio".equals(item.type()) && !"Freetext".equals(item.type())) return;
            if (disputed.value() == null && !"Radio".equals(item.type())) return;
            if (disputed.value() != null && !disputed.value().equals(original.value())) return;
            var validation = new Audit();
            var prior = normalize(item, original, context, filenames, validation);
            if (prior.status() != FillStatus.FILLED || prior.evidence().isEmpty()
                    || prior.evidence().stream().anyMatch(context::superseded)
                    || (disputed.value() == null && prior.evidence().stream().noneMatch(e -> "transcript".equals(e.type())))
                    || !errors(context, id, prior).isEmpty()) return;
            var checked = checkSource(item, prior, context, validation);
            if (checked.status() == FillStatus.FILLED) alternatives.put(id, checked);
        });
        return Map.copyOf(alternatives);
    }

    private static boolean claimsValue(FilledItem answer) {
        return answer.status() != FillStatus.NOT_APPLICABLE && answer.status() != FillStatus.MISSING
                && answer.value() != null;
    }

    private FilledItem checkSource(ChecklistItem item, FilledItem answer, SynthesisContext context, Audit audit) {
        if (answer.status() == FillStatus.CONFLICT) {
            var evidence = orEmpty(answer.evidence());
            if (evidence.stream().noneMatch(e -> "photo".equals(e.type()))
                    || evidence.stream().noneMatch(e -> "transcript".equals(e.type()) && !context.superseded(e))) {
                return reject(item.id(), answer, "Both sides of the disagreement need a verifiable source.", audit);
            }
        }
        if (!claimsValue(answer)) return answer;
        if (orEmpty(answer.evidence()).isEmpty()) {
            return reject(item.id(), answer, "No verifiable source for this answer.", audit);
        }
        if (RoofPitch.matches(item)) {
            var checked = RoofPitch.review(answer, citation -> !context.superseded(citation));
            if (checked.value() == null) {
                audit.downgraded++;
                audit.notes.add(item.id() + ": Withheld an unsupported roof pitch.");
            }
            return checked;
        }
        if ("Freetext".equals(item.type()) && CabinetIdentifier.isCabinetField(item.title())
                && !CabinetIdentifier.supported(answer, context.imageResult().observations())) {
            audit.downgraded++;
            audit.notes.add(item.id() + ": No separate cabinet identifier in the cited sources.");
            return new FilledItem(null, FillStatus.MISSING, null, List.of(), "No cabinet identifier documented.");
        }
        return answer;
    }

    private static FilledItem reject(String id, FilledItem answer, String reason, Audit audit) {
        audit.downgraded++;
        audit.notes.add(id + ": " + reason);
        return new FilledItem(null, FillStatus.NEEDS_HUMAN, null, answer.evidence(), reason);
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
                        .filter(filenames::contains).distinct().limit(part.maxAttachments() == null ? 50 : part.maxAttachments()).toList();
                if (!present.isEmpty()) kept.put(part.id(), present);
            } else if (slots.containsKey(part.id())) {
                kept.put(part.id(), value);
            }
        }
        return kept;
    }

    static Evidence verifyQuote(Evidence evidence, SynthesisContext context) {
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
                .filter(photo -> !Boolean.FALSE.equals(photo.usableForReading()) && photo.duplicateOf() == null)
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
        String photoValue = readingValue(field, chosen.reading());
        if (readings.stream().anyMatch(match -> !sameValue(photoValue, readingValue(field, match.reading())))
                && !citedPhotos.contains(chosen.file())) return fill;

        Set<Evidence> fieldClaims = new HashSet<>();
        for (TextClaim claim : orEmpty(context.textResult().claims())) {
            if (claim.supersededByLaterStatement() || claim.undecided() || claim.usesAmbiguousTerm()
                    || !sameField(field, normalizeLabel(claim.topic()))) continue;
            if (claim.quote() == null) continue;
            Evidence citation = verifyQuote(new Evidence("transcript", claim.file(), claim.segment(), claim.quote()), context);
            if (citation == null || context.superseded(citation)) continue;
            fieldClaims.add(citation);
            if (!evidence.contains(citation)) evidence.add(citation);
        }
        boolean conflict = evidence.stream()
                .filter(citation -> "transcript".equals(citation.type())
                        && (citation.segment() != null || citation.file() != null))
                .filter(citation -> !context.superseded(citation))
                .anyMatch(citation -> contradicts(field, fill.value(), photoValue, citation.quote(), fieldClaims.contains(citation)));
        if (!conflict) return fill;
        Evidence photoCitation = Evidence.photo(chosen.file());
        if (!evidence.contains(photoCitation)) evidence.add(0, photoCitation);
        String note = item.title() + " differs between the photo and the cited statement. The value comes from the photo.";
        ChecklistFlag flag = new ChecklistFlag("medium", note);
        if (!flags.contains(flag)) flags.add(flag);
        audit.notes.add(item.id() + ": " + note);
        return new FilledItem(photoValue, FillStatus.CONFLICT, chosen.reading().confidence(), List.copyOf(evidence), note);
    }

    private static String readingValue(String field, OcrReading reading) {
        String raw = reading.value().strip();
        if (!MeterIdentifier.isField(field)) return raw;
        String id = NUMBER_LABEL.matcher(raw).replaceFirst("");
        return IDENTIFIER.matcher(id.replaceAll("[\\h-]", "")).matches() ? id : raw;
    }

    private static boolean contradicts(String field, Object spoken, String photo, String quote, boolean fieldClaim) {
        if (sameValue(photo, quote) || verbatim(quote, photo) != null) return false;
        if (MeterIdentifier.isField(field) && spoken instanceof String id && sameValue(photo, id)
                && verbatim(quote, id) != null) return false;
        if (spoken instanceof String value && !sameValue(value, photo) && !value.isBlank()
                && verbatim(quote, value) != null) return true;
        if (!MeterIdentifier.isField(field) || !photo.matches("(?i)[a-z0-9 -]*[0-9][a-z0-9 -]*")) return false;
        // A short answer may inherit the subject from its question. Still require one verbatim ID.
        if (!fieldClaim && !MeterIdentifier.isField(quote)) return false;
        List<String> identifiers = IDENTIFIER.matcher(quote).results().map(MatchResult::group).distinct().toList();
        return identifiers.size() == 1 && !sameValue(identifiers.getFirst(), photo);
    }

    private static boolean sameField(String a, String b) {
        return !a.isEmpty() && (a.equals(b) || (MeterIdentifier.isField(a) && MeterIdentifier.isField(b)));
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
