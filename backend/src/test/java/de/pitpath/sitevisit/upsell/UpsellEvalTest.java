package de.pitpath.sitevisit.upsell;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.upsell.UpsellEngine.PhotoFinding;
import de.pitpath.sitevisit.upsell.UpsellEngine.Suggestion;
import de.pitpath.sitevisit.upsell.UpsellEngine.VisitInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Precision and recall of the upsell rules against the hand labels in {@code test-suite/upsell-labels.json}.
 * Input per visit: the reference checklist ({@code expected.json}), the visit's trades and date, and each non-distractor
 * photo's description from {@code meta.json} standing in for a correct photo analysis. Writes
 * {@code target/upsell-eval.json} with per-offer counts and every miss.
 *
 * <p>With {@code -Dupsell.fills=DIR} it scores saved pipeline output instead: {@code DIR/case-NN.filled.json} (the
 * visit's filled checklist) and optional {@code DIR/case-NN.photos.json} ({@code [{filename, observation}]}) for every
 * labelled case present, and writes {@code target/upsell-eval-replay.json}. Replay only reports; it asserts nothing.
 */
class UpsellEvalTest {

    private final ObjectMapper json = new ObjectMapper();
    private final ChecklistEngine checklistEngine = new ChecklistEngine();

    @Test
    void rulesMatchHandLabelledVisits() throws Exception {
        UpsellEngine engine = new UpsellEngine(UpsellRules.load(json), checklistEngine);
        Checklist checklist = json.readValue(Path.of("../datasets/checklist/checklist.example.en.json").toFile(), Checklist.class);
        JsonNode labels = json.readTree(Path.of("../test-suite/upsell-labels.json").toFile()).get("cases");
        String replay = System.getProperty("upsell.fills");

        Map<String, Map<String, int[]>> splits = new TreeMap<>();
        List<Map<String, Object>> misses = new ArrayList<>();
        Map<String, List<String>> predictions = new TreeMap<>();
        int evidenceMissing = 0;

        for (Iterator<String> it = labels.fieldNames(); it.hasNext(); ) {
            String caseId = it.next();
            Path saved = replay == null ? null : Path.of(replay, caseId + ".filled.json");
            if (saved != null && !Files.exists(saved)) continue;
            String split = labels.get(caseId).path("split").asText("dev");
            Map<String, int[]> perOffer = splits.computeIfAbsent(split, key -> {
                Map<String, int[]> counts = new TreeMap<>();
                engine.rules().offers().forEach(offer -> counts.put(offer.id(), new int[3]));
                return counts;
            });
            Path dir = Path.of("../test-suite/cases", caseId);
            JsonNode meta = json.readTree(dir.resolve("meta.json").toFile());
            FilledChecklist fill;
            List<PhotoFinding> photos = new ArrayList<>();
            if (saved == null) {
                fill = json.readValue(dir.resolve("expected.json").toFile(), FilledChecklist.class);
                meta.get("photos").fields().forEachRemaining(photo -> {
                    if (!"distractor".equals(photo.getValue().path("role").asText())) {
                        photos.add(new PhotoFinding(photo.getKey(), photo.getValue().path("shows").asText()));
                    }
                });
            } else {
                fill = json.readValue(saved.toFile(), FilledChecklist.class);
                Path observed = Path.of(replay, caseId + ".photos.json");
                if (Files.exists(observed)) {
                    for (JsonNode photo : json.readTree(observed.toFile())) {
                        PhotoObservation observation = photo.path("observation").isObject()
                                ? json.treeToValue(photo.get("observation"), PhotoObservation.class) : null;
                        PhotoFinding finding = UpsellService.photoFinding(photo.path("filename").asText(), observation);
                        if (finding != null) photos.add(finding);
                    }
                }
            }
            int year = LocalDate.parse(meta.get("visit_date").asText()).getYear();
            List<Suggestion> suggestions = engine.evaluate(new VisitInput(meta.get("scope").asText(), year, checklist, fill, photos));

            Set<String> expected = new TreeSet<>();
            labels.get(caseId).get("offers").forEach(offer -> expected.add(offer.asText()));
            Set<String> predicted = new TreeSet<>();
            for (Suggestion suggestion : suggestions) {
                predicted.add(suggestion.offer().id());
                if (suggestion.evidence().isEmpty() && !suggestion.offer().alwaysAvailable()) evidenceMissing++;
            }
            predictions.put(caseId, suggestions.stream().map(s -> s.offer().id()).toList());
            for (String offer : perOffer.keySet()) {
                int[] counts = perOffer.get(offer);
                boolean p = predicted.contains(offer);
                boolean e = expected.contains(offer);
                if (p && e) counts[0]++;
                if (p && !e) {
                    counts[1]++;
                    misses.add(Map.of("case", caseId, "split", split, "offer", offer, "kind", "false_positive", "reason", reason(suggestions, offer)));
                }
                if (!p && e) {
                    counts[2]++;
                    misses.add(Map.of("case", caseId, "split", split, "offer", offer, "kind", "false_negative"));
                }
            }
        }

        Map<String, int[]> pooled = new TreeMap<>();
        splits.values().forEach(counts -> counts.forEach((offer, c) -> {
            int[] sum = pooled.computeIfAbsent(offer, key -> new int[3]);
            for (int i = 0; i < 3; i++) sum[i] += c[i];
        }));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("visits", predictions.size());
        report.put("all", metrics(pooled, null));
        report.put("evidenceBased", metrics(pooled, "paperwork"));
        splits.forEach((split, counts) -> report.put(split, Map.of(
                "all", metrics(counts, null), "evidenceBased", metrics(counts, "paperwork"))));
        Map<String, Object> offers = new LinkedHashMap<>();
        pooled.forEach((offer, c) -> offers.put(offer, Map.of("tp", c[0], "fp", c[1], "fn", c[2])));
        report.put("offers", offers);
        report.put("misses", misses);
        report.put("predictions", predictions);
        Files.createDirectories(Path.of("target"));
        String output = replay == null ? "target/upsell-eval.json" : "target/upsell-eval-replay.json";
        json.enable(SerializationFeature.INDENT_OUTPUT).writeValue(Path.of(output).toFile(), report);
        System.out.println("Upsell eval: " + json.writer().withDefaultPrettyPrinter().writeValueAsString(Map.of(
                "pooled", report.get("evidenceBased"), "splits", splits.keySet(), "misses", misses)));

        assertThat(evidenceMissing).as("evidence-based suggestions without evidence").isZero();
        if (replay != null) return;
        @SuppressWarnings("unchecked") Map<String, Object> all = (Map<String, Object>) report.get("evidenceBased");
        assertThat((double) all.get("precision")).as("precision without the always-on paperwork service").isGreaterThanOrEqualTo(0.9);
        assertThat((double) all.get("recall")).as("recall without the always-on paperwork service").isGreaterThanOrEqualTo(0.9);
    }

    private static String reason(List<Suggestion> suggestions, String offer) {
        return suggestions.stream().filter(s -> s.offer().id().equals(offer)).findFirst()
                .map(s -> (s.reason() == null ? "" : s.reason().en()) + " " + s.evidence()).orElse("");
    }

    private static Map<String, Object> metrics(Map<String, int[]> perOffer, String exclude) {
        int tp = 0, fp = 0, fn = 0;
        for (var entry : perOffer.entrySet()) {
            if (entry.getKey().equals(exclude)) continue;
            tp += entry.getValue()[0];
            fp += entry.getValue()[1];
            fn += entry.getValue()[2];
        }
        double precision = tp + fp == 0 ? 1 : (double) tp / (tp + fp);
        double recall = tp + fn == 0 ? 1 : (double) tp / (tp + fn);
        return Map.of("tp", tp, "fp", fp, "fn", fn,
                "precision", Math.round(precision * 1000) / 1000.0, "recall", Math.round(recall * 1000) / 1000.0);
    }
}
