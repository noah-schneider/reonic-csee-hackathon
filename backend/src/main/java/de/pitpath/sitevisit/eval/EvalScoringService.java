package de.pitpath.sitevisit.eval;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.AppProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.PipelineOrchestrator;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import de.pitpath.sitevisit.requests.EvalRequest;
import de.pitpath.sitevisit.services.VisitInputFolder;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class EvalScoringService {

    private static final Pattern CASE_ID = Pattern.compile(EvalRequest.CASE_ID);
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Set<String> GENERAL_PV_KEYS = Set.of(
            "timeline", "ownership", "listed building", "when should the project be carried out",
            "the building listed", "heritage protection");
    private static final Set<String> STOP_WORDS = Set.of("a", "an", "the", "of", "in", "on", "to", "for", "is", "at", "and",
            "as", "with", "by", "be", "it", "or", "that", "there", "are", "this", "from",
            "im", "am", "auf", "für", "der", "die", "das", "den", "dem", "ein", "eine", "und", "mit", "ist");
    private static final List<String> METRICS = List.of("key_assertion_score", "status_accuracy", "choice_accuracy",
            "slot_accuracy", "slot_f1", "slot_precision", "slot_recall", "slot_status_f1", "photo_quality_accuracy",
            "freetext_accuracy", "flag_recall", "flag_precision", "flag_reference_recall",
            "flag_f1", "verification_valid");

    private final AppProperties properties;
    private final ObjectMapper mapper;
    private final ChecklistEngine engine;
    private final VisitInputFolder inputFolders;
    private final ImageThumbnailService images;
    private final PipelineOrchestrator pipeline;
    private final PipelineTracer tracer;
    private final SemanticGrader grader;

    public Report run(List<String> requestedCases, String requestedLabel) {
        return run(requestedCases, requestedLabel, ignored -> {});
    }

    Report run(List<String> requestedCases, String requestedLabel, Consumer<CaseResult> onCaseComplete) {
        String label = requestedLabel == null || requestedLabel.isBlank() ? "eval-" + Instant.now() : requestedLabel.trim();
        Path suite = Path.of(properties.testSuiteDir());
        List<String> ids = caseIds(requestedCases, suite);
        List<CaseResult> results = new ArrayList<>();
        try {
            Checklist template = mapper.readValue(Path.of(properties.datasetsDir(), "checklist", "checklist.example.en.json")
                    .toFile(), Checklist.class);
            for (String id : ids) {
                CaseResult result = runCase(suite.resolve("cases"), id, label, template);
                results.add(result);
                tracer.flush();
                onCaseComplete.accept(result);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the evaluation checklist", e);
        } finally {
            tracer.flush();
        }
        return new Report(label, List.copyOf(results));
    }

    List<String> caseIds(List<String> requested, Path suite) {
        List<String> ids = requested;
        if (ids == null || ids.isEmpty()) {
            // Generation can be in progress. Only the manifest defines a complete batch.
            try {
                var cases = mapper.readTree(suite.resolve("manifest.json").toFile()).path("cases");
                if (!cases.isArray() || cases.isEmpty()) throw new BadRequestException("Empty evaluation manifest");
                ids = new ArrayList<>();
                for (var entry : cases) ids.add(entry.path("id").asText());
            } catch (IOException e) {
                throw new IllegalStateException("Could not read the evaluation manifest", e);
            }
        }
        for (String id : ids) {
            if (id == null || !CASE_ID.matcher(id).matches()) throw new BadRequestException("Invalid evaluation case ID");
            Path dir = suite.resolve("cases").resolve(id);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(dir.resolve("input"), LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(dir.resolve("meta.json"), LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(dir.resolve("expected.json"), LinkOption.NOFOLLOW_LINKS)) {
                throw new BadRequestException("Unavailable or incomplete evaluation case " + id);
            }
        }
        return ids.stream().distinct().toList();
    }

    private CaseResult runCase(Path cases, String id, String label, Checklist template) {
        Path directory = cases.resolve(id);
        String category = "unknown";
        String traceId = null;
        try {
            VisitInputFolder.Input input = inputFolders.read(directory.resolve("input"));
            List<PhotoInput> photos = input.photos().stream().map(photo -> new PhotoInput(null, photo.filename(),
                    photo.contentType(), images.sha256(photo.bytes()), photo::bytes, null)).toList();
            long started = System.nanoTime();
            PipelineExecutionOutput output = pipeline.executeInMemory(template, photos, input.transcript(),
                    input.extraDocuments(), Map.of(), label, List.of("eval", id), null);
            long elapsed = (System.nanoTime() - started) / 1_000_000;
            traceId = output.langfuseTraceId();
            // The visit has closed. Only now open the scoring material.
            CaseMetadata meta = mapper.readValue(directory.resolve("meta.json").toFile(), CaseMetadata.class);
            category = meta.category();
            FilledChecklist expected = mapper.readValue(directory.resolve("expected.json").toFile(), FilledChecklist.class);
            var grade = grader.grade(label, id, template, expected, output, meta.fixtureModels());
            CaseResult result = score(id, category, meta, template, expected, output, grade, elapsed);
            recordScores(traceId, result);
            return result;
        } catch (IOException | RuntimeException e) {
            if (e instanceof PipelineOrchestrator.ExecutionFailed failure) traceId = failure.traceId();
            String reason = e instanceof PipelineOrchestrator.ExecutionFailed ? e.getMessage()
                    : "Evaluation failed (" + e.getClass().getSimpleName() + ").";
            Map<String, Double> failedScores = new LinkedHashMap<>();
            METRICS.forEach(metric -> failedScores.put(metric, 0.0));
            CaseResult result = new CaseResult(id, category, traceId, failedScores, List.of(), List.of(reason),
                    reason, null, List.of(), null, null, null, Map.of(), null, null);
            recordScores(traceId, result);
            return result;
        }
    }

    CaseResult score(String id, String category, CaseMetadata meta, Checklist template, FilledChecklist expected,
                     PipelineExecutionOutput output, SemanticGrader.Grade grade) {
        return score(id, category, meta, template, expected, output, grade, null);
    }

    private CaseResult score(String id, String category, CaseMetadata meta, Checklist template, FilledChecklist expected,
                             PipelineExecutionOutput output, SemanticGrader.Grade grade, Long inferenceMillis) {
        FilledChecklist actual = output.filledChecklist();
        var index = engine.indexById(template);
        KeyAssertions assertions = meta.keyAssertions() == null
                ? new KeyAssertions(List.of(), List.of(), List.of(), List.of()) : meta.keyAssertions();
        Set<String> optional = new HashSet<>(safe(assertions.optionalDuplicates()));
        Set<String> hiddenExpected = engine.hiddenItemIds(template, expected);
        Set<String> hiddenActual = engine.hiddenItemIds(template, actual);
        List<ItemResult> items = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        Tally key = new Tally();
        Tally statuses = new Tally();
        Tally choices = new Tally();
        Tally slots = new Tally();
        Tally quality = new Tally();
        List<SlotResult> photoSlots = new ArrayList<>();
        Tally flags = new Tally();
        Tally freeText = new Tally();
        PhotoTally photos = new PhotoTally();

        expected.items().forEach((itemId, expect) -> {
            IndexedItem indexed = index.get(itemId);
            if (indexed == null || hiddenExpected.contains(itemId)) return;
            ChecklistItem item = indexed.item();
            FilledItem got = visibleItem(actual, hiddenActual, itemId);
            boolean statusMatches = statusMatches(indexed, expect, got);
            boolean valuesMatch = valueMatches(item, expect.value(), got == null ? null : got.value(), optional, grade);
            if (lenientGeneralPv(indexed, expect, got)) valuesMatch = true;
            statuses.add(statusMatches);
            if (Set.of("Radio", "Checkbox").contains(item.type()) && hasValue(expect.value())) choices.add(valuesMatch);
            if ("Checkbox".equals(item.type()) && "Photo quality check".equalsIgnoreCase(item.title())
                    && expect.status() == FillStatus.FILLED) quality.add(statusMatches && valuesMatch);
            if ("Freetext".equals(item.type()) && expect.status() != FillStatus.NOT_APPLICABLE
                    && expect.status() != FillStatus.MISSING) freeText.add(statusMatches && valuesMatch);
            if ("Image".equals(item.type())) {
                for (ChecklistPart part : item.safeParts()) {
                    Set<String> expectedFiles = files(expect.value(), part.id(), optional);
                    Set<String> actualFiles = files(got == null ? null : got.value(), part.id(), optional);
                    photos.add(expectedFiles, actualFiles, statusMatches);
                    FilledItem draft = output.draft() == null ? null : output.draft().items().get(itemId);
                    Set<String> proposed = files(draft == null ? null : draft.value(), part.id(), optional);
                    List<String> candidates = output.imageResult() == null ? List.of() : output.imageResult().observations()
                            .stream().filter(photo -> photo.candidatePartIds().contains(part.id()))
                            .map(PhotoObservation::filename).filter(file -> !optional.contains(file)).toList();
                    if (!expectedFiles.isEmpty() || !actualFiles.isEmpty() || !proposed.isEmpty() || !candidates.isEmpty()) {
                        photoSlots.add(new SlotResult(itemId, part.id(), part.displayLabel(), status(expect), status(got),
                                expectedFiles, candidates, proposed, actualFiles));
                    }
                    if (expect.status() != FillStatus.NOT_APPLICABLE && (!expectedFiles.isEmpty() || !actualFiles.isEmpty())) {
                        slots.add(expectedFiles.equals(actualFiles));
                    }
                }
            }
            items.add(new ItemResult(itemId, item.title(), status(expect), status(got), statusMatches, valuesMatch));
        });
        for (KeyItem assertion : safe(assertions.items())) {
            IndexedItem indexed = index.get(assertion.itemId());
            FilledItem got = visibleItem(actual, hiddenActual, assertion.itemId());
            FilledItem expect = new FilledItem(assertion.value(), assertion.status(), null, null, null);
            boolean passed = indexed != null && statusMatches(indexed, expect, got)
                    && (lenientGeneralPv(indexed, expect, got)
                    || valueMatches(indexed.item(), expect.value(), got == null ? null : got.value(), optional, grade));
            key.add(passed);
            if (!passed) failures.add("Key item " + assertion.title() + " expected " + status(expect) + ", got "
                    + status(got) + (status(expect) == status(got) ? " with a different value" : ""));
        }

        for (List<String> group : safe(assertions.flagsAnyOf())) {
            boolean found = safe(actual.flags()).stream().anyMatch(flag -> group.stream()
                    .anyMatch(keyword -> normalized(flag.text()).contains(normalized(keyword))));
            key.add(found);
            flags.add(found);
            if (!found) failures.add("Missing flag for " + String.join(" / ", group));
        }
        if (safe(assertions.flagsAnyOf()).isEmpty()) {
            for (ChecklistFlag expectedFlag : safe(expected.flags())) {
                boolean found = safe(actual.flags()).stream().anyMatch(flag -> similarText(expectedFlag.text(), flag.text()));
                flags.add(found);
                if (!found) failures.add("An expected flag was not matched by keyword overlap");
            }
        }

        Set<String> assigned = new HashSet<>();
        for (var entry : actual.items().entrySet()) {
            IndexedItem indexed = index.get(entry.getKey());
            if (indexed != null && "Image".equals(indexed.item().type())) {
                List<ChecklistPart> parts = indexed.item().safeParts();
                parts.forEach(part -> assigned.addAll(files(entry.getValue().value(), part.id(), Set.of())));
            }
        }
        for (String filename : safe(assertions.mustStayUnassigned())) {
            boolean unassigned = !assigned.contains(filename);
            key.add(unassigned);
            if (!unassigned) failures.add("Distractor assigned to a photo slot: " + filename);
        }

        Map<String, Double> scores = new LinkedHashMap<>();
        scores.put("key_assertion_score", key.score());
        scores.put("status_accuracy", statuses.score());
        scores.put("choice_accuracy", choices.score());
        scores.put("slot_accuracy", slots.score());
        scores.put("slot_f1", photos.totals().f1());
        scores.put("slot_precision", ratio(photos.correct, photos.predicted, photos.expected == 0));
        scores.put("slot_recall", ratio(photos.correct, photos.expected, true));
        scores.put("slot_status_f1", ratio(2 * photos.statusCorrect, photos.expected + photos.predicted, true));
        scores.put("photo_quality_accuracy", quality.score());
        scores.put("freetext_accuracy", freeText.score());
        scores.put("flag_recall", flags.score());
        int predicted = safe(actual.flags()).size();
        int references = safe(expected.flags()).size();
        double precision = ratio(grade.relevantPredictions().size(), predicted, references == 0);
        double recall = ratio(grade.coveredReferences().size(), references, true);
        scores.put("flag_precision", precision);
        scores.put("flag_reference_recall", recall);
        scores.put("flag_f1", precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall));
        scores.put("verification_valid", output.verificationReport().valid() ? 1.0 : 0.0);
        if (!output.verificationReport().valid()) failures.add("Checklist validation still has errors");
        Map<String, List<OcrReading>> readings = new LinkedHashMap<>();
        if (output.imageResult() != null) {
            for (var photo : output.imageResult().observations()) {
                readings.put(photo.filename(), photo.ocrReadings().stream().filter(OcrReading::legible).toList());
            }
        }
        return new CaseResult(id, category, output.langfuseTraceId(), Collections.unmodifiableMap(scores),
                List.copyOf(items), List.copyOf(failures), null, photos.totals(), List.copyOf(photoSlots),
                grade, output.verificationReport(), inferenceMillis, readings, output.evidence(), actual);
    }

    private void recordScores(String traceId, CaseResult result) {
        if (traceId == null) return;
        String mismatches = result.items().stream().filter(item -> !item.statusMatches() || !item.valueMatches())
                .map(ItemResult::title).limit(12).collect(java.util.stream.Collectors.joining(", "));
        String comment = String.join(". ", result.failures());
        if (!mismatches.isBlank()) comment += (comment.isBlank() ? "" : ". ") + "Other item mismatches: " + mismatches;
        String scoreComment = comment.length() <= 1800 ? comment : comment.substring(0, 1800);
        result.scores().forEach((metric, score) -> tracer.recordScore(traceId, null, metric, score, scoreComment));
    }

    private static FilledItem visibleItem(FilledChecklist fill, Set<String> hidden, String id) {
        return hidden.contains(id) ? null : fill.items().get(id);
    }

    private static FillStatus status(FilledItem item) {
        return item == null || item.status() == null ? FillStatus.MISSING : item.status();
    }

    private static boolean statusMatches(IndexedItem indexed, FilledItem expected, FilledItem actual) {
        return status(expected) == status(actual) || lenientGeneralPv(indexed, expected, actual);
    }

    private static boolean lenientGeneralPv(IndexedItem indexed, FilledItem expected, FilledItem actual) {
        String title = normalized(indexed.item().title());
        return status(expected) == FillStatus.NOT_APPLICABLE && status(actual) == FillStatus.FILLED
                && normalized(indexed.blockName()).contains("pv")
                && GENERAL_PV_KEYS.stream().anyMatch(title::contains);
    }

    private boolean valueMatches(ChecklistItem item, Object expected, Object actual, Set<String> optional,
                                 SemanticGrader.Grade grade) {
        // A completed check with no passing options is different from an omitted answer.
        if ("Checkbox".equals(item.type()) && expected instanceof Collection<?> check && check.isEmpty()) {
            return actual instanceof Collection<?> selection && selection.isEmpty();
        }
        if (!hasValue(expected) && !hasValue(actual)) return true;
        return switch (item.type()) {
            case "Radio" -> engine.findPart(item, expected).isPresent()
                    && engine.findPart(item, expected).equals(engine.findPart(item, actual));
            case "Checkbox" -> expected instanceof Collection<?> want && actual instanceof Collection<?> got
                    && choices(item, want).equals(choices(item, got));
            case "Image" -> imageMatches(item, expected, actual, optional);
            case "Freetext" -> expected instanceof String want && actual instanceof String got
                    && (want.strip().equalsIgnoreCase(got.strip()) || (grade.matchingText().contains(item.id())
                    && SemanticGrader.preservesNumbers(want, got)));
            default -> Objects.equals(expected, actual);
        };
    }

    // Key assertions can use the human-readable slot title. Full fills always use part IDs.
    private boolean imageMatches(ChecklistItem item, Object expected, Object actual, Set<String> optional) {
        Map<String, Object> canonical = new HashMap<>();
        if (expected instanceof Map<?, ?> slots) {
            for (var entry : slots.entrySet()) {
                var part = engine.findPart(item, entry.getKey());
                if (part.isEmpty()) return false;
                canonical.put(part.get().id(), entry.getValue());
            }
        }
        return item.safeParts().stream().allMatch(part ->
                files(canonical, part.id(), optional).equals(files(actual, part.id(), optional)));
    }

    private Set<String> choices(ChecklistItem item, Collection<?> values) {
        Set<String> ids = new HashSet<>();
        values.forEach(v -> ids.add(engine.findPart(item, v).map(ChecklistPart::id).orElse(String.valueOf(v))));
        return ids;
    }

    private static boolean hasValue(Object value) {
        return switch (value) {
            case null -> false;
            case String text -> !text.isBlank();
            case Collection<?> collection -> !collection.isEmpty();
            case Map<?, ?> map -> !map.isEmpty();
            default -> true;
        };
    }

    private static Set<String> files(Object value, String partId, Set<String> optional) {
        if (!(value instanceof Map<?, ?> slots) || !(slots.get(partId) instanceof Collection<?> names)) return Set.of();
        Set<String> result = new LinkedHashSet<>();
        names.stream().filter(String.class::isInstance).map(String.class::cast)
                .filter(name -> !optional.contains(name)).forEach(result::add);
        return result;
    }

    private static boolean similarText(String expected, String actual) {
        String normalizedExpected = normalized(expected);
        String normalizedActual = normalized(actual);
        if (normalizedExpected.equals(normalizedActual)) return true;
        if (normalizedExpected.isBlank() || normalizedActual.isBlank()) return false;
        List<String> expectedTokens = List.of(normalizedExpected.split(" "));
        List<String> actualTokens = List.of(normalizedActual.split(" "));
        Set<String> requiredNumbers = new HashSet<>();
        expectedTokens.stream().filter(token -> token.chars().anyMatch(Character::isDigit)).forEach(requiredNumbers::add);
        if (!actualTokens.containsAll(requiredNumbers)) return false;
        Set<String> wanted = new HashSet<>(expectedTokens);
        wanted.removeAll(STOP_WORDS);
        Set<String> found = new HashSet<>(actualTokens);
        found.removeAll(STOP_WORDS);
        if (wanted.isEmpty() || found.isEmpty()) return false;
        long common = wanted.stream().filter(found::contains).count();
        return common >= (wanted.size() <= 2 ? wanted.size() : Math.ceil(wanted.size() * 0.55))
                && common >= found.size() * 0.25;
    }

    private static String normalized(String text) {
        if (text == null) return "";
        return String.join(" ", WORD.matcher(text.toLowerCase(Locale.ROOT)).results().map(MatchResult::group).toList());
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static double ratio(int matches, int total, boolean perfectIfEmpty) {
        return total == 0 ? (perfectIfEmpty ? 1.0 : 0.0) : (double) matches / total;
    }

    private static final class PhotoTally {
        private int correct, statusCorrect, expected, predicted;

        void add(Set<String> wanted, Set<String> found, boolean statusMatches) {
            expected += wanted.size();
            predicted += found.size();
            for (String file : found) {
                if (!wanted.contains(file)) continue;
                correct++;
                if (statusMatches) statusCorrect++;
            }
        }

        PhotoCounts totals() {
            return new PhotoCounts(correct, expected, predicted);
        }
    }

    public record PhotoCounts(int correct, int expected, int predicted) {
        double f1() {
            return ratio(2 * correct, expected + predicted, true);
        }
    }

    private static final class Tally {
        private int total;
        private int correct;

        private void add(boolean passed) {
            total++;
            if (passed) correct++;
        }

        private double score() {
            return total == 0 ? 1.0 : (double) correct / total;
        }
    }

    public record Report(String label, List<CaseResult> cases) {}
    public record SlotResult(String itemId, String partId, String slot, FillStatus expectedStatus, FillStatus actualStatus,
                             Set<String> expected, List<String> candidates, Set<String> proposed, Set<String> assigned) {}
    public record CaseResult(String caseId, String category, String traceId, Map<String, Double> scores,
                             List<ItemResult> items, List<String> failures, String error, PhotoCounts photos,
                             List<SlotResult> photoSlots, SemanticGrader.Grade grade, VerificationReport verification,
                             Long inferenceMillis, Map<String, List<OcrReading>> ocrReadings, VisitEvidence evidence,
                             @JsonIgnore FilledChecklist filledChecklist) {}
    public record ItemResult(String itemId, String title, FillStatus expectedStatus, FillStatus actualStatus,
                             boolean statusMatches, boolean valueMatches) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CaseMetadata(String category, @JsonProperty("key_assertions") KeyAssertions keyAssertions, Generation generation) {
        CaseMetadata(String category, KeyAssertions keyAssertions) {
            this(category, keyAssertions, null);
        }

        Map<String, String> fixtureModels() {
            return generation == null || generation.models() == null ? Map.of() : generation.models();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Generation(Map<String, String> models) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KeyAssertions(List<KeyItem> items, @JsonProperty("flags_any_of") List<List<String>> flagsAnyOf,
                         @JsonProperty("must_stay_unassigned") List<String> mustStayUnassigned,
                         @JsonProperty("optional_duplicates") List<String> optionalDuplicates) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KeyItem(@JsonProperty("item_id") String itemId, String title, FillStatus status, Object value) {}
}
