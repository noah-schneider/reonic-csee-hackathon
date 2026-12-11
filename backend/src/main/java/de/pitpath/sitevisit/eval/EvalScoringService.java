package de.pitpath.sitevisit.eval;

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

    private static final Pattern CASE_ID = Pattern.compile("case-(0[1-9]|[12][0-9]|30)");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Set<String> GENERAL_PV_KEYS = Set.of(
            "timeline", "ownership", "listed building", "when should the project be carried out",
            "the building listed", "heritage protection");
    private static final Set<String> STOP_WORDS = Set.of("a", "an", "the", "of", "in", "on", "to", "for", "is", "at", "and",
            "as", "with", "by", "be", "it", "or", "that", "there", "are", "this", "from",
            "im", "am", "auf", "für", "der", "die", "das", "den", "dem", "ein", "eine", "und", "mit", "ist");
    private static final List<String> METRICS = List.of("key_assertion_score", "status_accuracy", "choice_accuracy",
            "slot_accuracy", "flag_recall", "verification_valid");

    private final AppProperties properties;
    private final ObjectMapper mapper;
    private final ChecklistEngine engine;
    private final VisitInputFolder inputFolders;
    private final ImageThumbnailService images;
    private final PipelineOrchestrator pipeline;
    private final PipelineTracer tracer;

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

    private List<String> caseIds(List<String> requested, Path suite) {
        List<String> ids = requested == null || requested.isEmpty()
                ? java.util.stream.IntStream.rangeClosed(1, 30).mapToObj(n -> "case-%02d".formatted(n)).toList()
                : requested.stream().distinct().toList();
        if (ids.stream().anyMatch(id -> id == null || !CASE_ID.matcher(id).matches()
                || !Files.isDirectory(suite.resolve("cases").resolve(id), LinkOption.NOFOLLOW_LINKS))) {
            throw new BadRequestException("Evaluation cases must be available IDs from case-01 to case-30");
        }
        return ids;
    }

    private CaseResult runCase(Path cases, String id, String label, Checklist template) {
        Path directory = cases.resolve(id);
        String category = "unknown";
        String traceId = null;
        try {
            CaseMetadata meta = mapper.readValue(directory.resolve("meta.json").toFile(), CaseMetadata.class);
            category = meta.category();
            FilledChecklist expected = mapper.readValue(directory.resolve("expected.json").toFile(), FilledChecklist.class);
            VisitInputFolder.Input input = inputFolders.read(directory.resolve("input"));
            List<PhotoInput> photos = input.photos().stream().map(photo -> new PhotoInput(null, photo.filename(),
                    photo.contentType(), images.sha256(photo.bytes()), photo::bytes, null)).toList();
            PipelineExecutionOutput output = pipeline.executeInMemory(template, photos, input.transcript(),
                    input.extraDocuments(), Map.of(), label, List.of("eval", category, id), null);
            traceId = output.langfuseTraceId();
            CaseResult result = score(id, category, meta, template, expected, output);
            recordScores(traceId, result);
            return result;
        } catch (IOException | RuntimeException e) {
            if (e instanceof PipelineOrchestrator.ExecutionFailed failure) traceId = failure.traceId();
            String reason = e instanceof PipelineOrchestrator.ExecutionFailed ? e.getMessage()
                    : "Evaluation failed (" + e.getClass().getSimpleName() + ").";
            Map<String, Double> failedScores = new LinkedHashMap<>();
            METRICS.forEach(metric -> failedScores.put(metric, 0.0));
            CaseResult result = new CaseResult(id, category, traceId, failedScores, List.of(), List.of(reason), reason);
            recordScores(traceId, result);
            return result;
        }
    }

    CaseResult score(String id, String category, CaseMetadata meta, Checklist template, FilledChecklist expected,
                     PipelineExecutionOutput output) {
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
        Tally flags = new Tally();

        expected.items().forEach((itemId, expect) -> {
            IndexedItem indexed = index.get(itemId);
            if (indexed == null || hiddenExpected.contains(itemId)) return;
            ChecklistItem item = indexed.item();
            FilledItem got = visibleItem(actual, hiddenActual, itemId);
            boolean statusMatches = statusMatches(indexed, expect, got);
            boolean valuesMatch = valueMatches(item, expect.value(), got == null ? null : got.value(), optional);
            if (lenientGeneralPv(indexed, expect, got)) valuesMatch = true;
            statuses.add(statusMatches);
            if (Set.of("Radio", "Checkbox").contains(item.type()) && hasValue(expect.value())) choices.add(valuesMatch);
            if ("Image".equals(item.type()) && expect.status() != FillStatus.NOT_APPLICABLE) {
                for (ChecklistPart part : item.safeParts()) {
                    Set<String> expectedFiles = files(expect.value(), part.id(), optional);
                    Set<String> actualFiles = files(got == null ? null : got.value(), part.id(), optional);
                    if (!expectedFiles.isEmpty() || !actualFiles.isEmpty()) slots.add(expectedFiles.equals(actualFiles));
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
                    || valueMatches(indexed.item(), expect.value(), got == null ? null : got.value(), optional));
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
                parts.forEach(part -> assigned.addAll(files(entry.getValue().value(), part.id(), optional)));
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
        scores.put("flag_recall", flags.score());
        scores.put("verification_valid", output.verificationReport().valid() ? 1.0 : 0.0);
        if (!output.verificationReport().valid()) failures.add("Checklist validation still has errors");
        return new CaseResult(id, category, output.langfuseTraceId(), Collections.unmodifiableMap(scores),
                List.copyOf(items), List.copyOf(failures), null);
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

    private boolean valueMatches(ChecklistItem item, Object expected, Object actual, Set<String> optional) {
        if (!hasValue(expected) && !hasValue(actual)) return true;
        return switch (item.type()) {
            case "Radio" -> engine.findPart(item, expected).isPresent()
                    && engine.findPart(item, expected).equals(engine.findPart(item, actual));
            case "Checkbox" -> expected instanceof Collection<?> want && actual instanceof Collection<?> got
                    && choices(item, want).equals(choices(item, got));
            case "Image" -> item.safeParts().stream().allMatch(part ->
                    files(expected, part.id(), optional).equals(files(actual, part.id(), optional)));
            case "Freetext" -> expected instanceof String want && actual instanceof String got && similarText(want, got);
            default -> Objects.equals(expected, actual);
        };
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
        Set<String> result = new HashSet<>();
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
    public record CaseResult(String caseId, String category, String traceId, Map<String, Double> scores,
                             List<ItemResult> items, List<String> failures, String error) {}
    public record ItemResult(String itemId, String title, FillStatus expectedStatus, FillStatus actualStatus,
                             boolean statusMatches, boolean valueMatches) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CaseMetadata(String category, @JsonProperty("key_assertions") KeyAssertions keyAssertions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KeyAssertions(List<KeyItem> items, @JsonProperty("flags_any_of") List<List<String>> flagsAnyOf,
                         @JsonProperty("must_stay_unassigned") List<String> mustStayUnassigned,
                         @JsonProperty("optional_duplicates") List<String> optionalDuplicates) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KeyItem(@JsonProperty("item_id") String itemId, String title, FillStatus status, Object value) {}
}
