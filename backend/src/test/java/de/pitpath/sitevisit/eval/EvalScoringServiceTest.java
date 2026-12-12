package de.pitpath.sitevisit.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalScoringServiceTest {

    @Test
    void selectsManifestCasesAndRejectsAnIncompleteBatchBeforeModelCalls(@TempDir Path suite) throws Exception {
        var service = new EvalScoringService(null, new ObjectMapper(), null, null, null, null, null, null);
        Files.writeString(suite.resolve("manifest.json"), """
                {"cases":[{"id":"case-31"},{"id":"case-02"}]}
                """);
        for (String id : List.of("case-02", "case-31", "case-100")) {
            var dir = suite.resolve("cases").resolve(id);
            Files.createDirectories(dir.resolve("input"));
            Files.writeString(dir.resolve("meta.json"), "{}");
            Files.writeString(dir.resolve("expected.json"), "{}");
        }
        Files.createDirectories(suite.resolve("cases/case-32/input"));
        assertThat(service.caseIds(null, suite)).containsExactly("case-31", "case-02");
        assertThat(service.caseIds(List.of("case-100", "case-100"), suite)).containsExactly("case-100");
        for (String invalid : List.of("case-32", "case-00", "../case-02", "case-02/input")) {
            assertThatThrownBy(() -> service.caseIds(List.of("case-02", invalid), suite))
                    .isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void scoresAssertionsUsingCanonicalChoicesAndIgnoresOptionalDuplicatePhotos() throws Exception {
        var checklist = conditionalChecklist();
        var service = new EvalScoringService(null, null, new ChecklistEngine(), null, null, null, null, null);
        var expected = new FilledChecklist(Map.of("gate", filled("yes"), "slot", filled(Map.of("close", List.of("meter.jpg"))),
                "meter", filled("1EMH123456")), List.of());
        var actual = new FilledChecklist(Map.of("gate", filled("Yes"),
                "slot", filled(Map.of("close", List.of("meter.jpg", "optional.jpg"))),
                "meter", filled("1EMH999999")), List.of(new ChecklistFlag("medium", "Meter ID unreadable")));
        var verification = new VerificationReport(true, 0, 0, 0, 0, 0, List.of(), List.of());
        var result = new PipelineExecutionOutput(actual, null, null, verification, "trace-id", actual);
        var assertions = new EvalScoringService.KeyAssertions(
                List.of(new EvalScoringService.KeyItem("meter", "Meter number", FillStatus.FILLED, "1EMH123456")),
                List.of(List.of("unreadable", "blur")), List.of("distractor.jpg"), List.of("optional.jpg"));
        var metadata = new EvalScoringService.CaseMetadata("photo-quality", assertions);

        var scored = service.score("case-01", "photo-quality", metadata, checklist, expected, result,
                new SemanticGrader.Grade(Set.of(), Set.of(), Set.of()));

        assertThat(scored.scores()).containsEntry("key_assertion_score", 2.0 / 3)
                .containsEntry("status_accuracy", 1.0).containsEntry("slot_accuracy", 1.0)
                .containsEntry("choice_accuracy", 1.0).containsEntry("flag_recall", 1.0)
                .containsEntry("verification_valid", 1.0);
        assertThat(scored.failures()).singleElement().asString().contains("Meter number", "different value");
    }

    @Test
    void creditsPartialPhotoSetsAndPenalizesExtraWarningsWithoutChangingStrictSlotAccuracy() throws Exception {
        var checklist = conditionalChecklist();
        var service = new EvalScoringService(null, null, new ChecklistEngine(), null, null, null, null, null);
        var expected = new FilledChecklist(Map.of("gate", filled("yes"), "slot",
                filled(Map.of("close", List.of("a.jpg", "b.jpg")))), List.of(new ChecklistFlag("high", "Check meter")));
        var actual = new FilledChecklist(Map.of("gate", filled("yes"), "slot",
                filled(Map.of("close", List.of("a.jpg", "c.jpg")))), List.of(new ChecklistFlag("high", "Check meter"),
                new ChecklistFlag("high", "Unrelated risk")));
        var output = new PipelineExecutionOutput(actual, null, null,
                new VerificationReport(true, 0, 0, 0, 0, 0, List.of(), List.of()), "trace", actual);
        var key = new EvalScoringService.KeyItem("slot", "Meter photo", FillStatus.FILLED,
                Map.of("Close-up", List.of("a.jpg", "c.jpg")));
        var meta = new EvalScoringService.CaseMetadata("quality",
                new EvalScoringService.KeyAssertions(List.of(key), null, null, null));
        var result = service.score("case-01", "quality", meta, checklist, expected, output,
                new SemanticGrader.Grade(Set.of(), Set.of(0), Set.of(0)));
        assertThat(result.scores()).containsEntry("slot_accuracy", 0.0).containsEntry("slot_f1", 0.5)
                .containsEntry("flag_precision", 0.5).containsEntry("flag_reference_recall", 1.0)
                .containsEntry("flag_f1", 2.0 / 3).containsEntry("key_assertion_score", 1.0);
    }

    @Test
    void distinguishesCorrectRoutingFromAFalseClaimThatTheReadingIsUsable() throws Exception {
        var checklist = conditionalChecklist();
        var service = new EvalScoringService(null, null, new ChecklistEngine(), null, null, null, null, null);
        var slot = Map.of("close", List.of("glare.jpg"));
        var expected = new FilledChecklist(Map.of("gate", filled("yes"), "slot",
                new FilledItem(slot, FillStatus.NEEDS_HUMAN, null, null, null)), List.of());
        var actual = new FilledChecklist(Map.of("gate", filled("yes"), "slot", filled(slot)), List.of());
        var draft = new FilledChecklist(Map.of("gate", filled("yes")), List.of());
        var output = new PipelineExecutionOutput(actual, null, null,
                new VerificationReport(true, 0, 0, 0, 0, 0, List.of(), List.of()), "trace", draft);
        var result = service.score("case-01", "quality", new EvalScoringService.CaseMetadata("quality", null),
                checklist, expected, output, new SemanticGrader.Grade(Set.of(), Set.of(), Set.of()));
        assertThat(result.scores()).containsEntry("slot_precision", 1.0).containsEntry("slot_recall", 1.0)
                .containsEntry("slot_f1", 1.0).containsEntry("slot_status_f1", 0.0);
        assertThat(result.photoSlots().getFirst().proposed()).isEmpty();
        assertThat(result.photoSlots().getFirst().assigned()).containsExactly("glare.jpg");
    }

    @Test
    void scoresAnExplicitEmptyQualityCheckDifferentlyFromAMissingValue() throws Exception {
        var checklist = new ObjectMapper().readValue("""
                {"blocks":[{"segments":[{"items":[{"id":"check","type":"Checkbox","title":"Photo quality check",
                "parts":[{"id":"bright","text":"Correct brightness"}]}]}]}]}
                """, Checklist.class);
        var service = new EvalScoringService(null, null, new ChecklistEngine(), null, null, null, null, null);
        var expected = new FilledChecklist(Map.of("check", filled(List.of())), List.of());
        for (var answer : List.of(filled(null), filled(List.of()), filled(List.of("bright")))) {
            var actual = new FilledChecklist(Map.of("check", answer), List.of());
            var output = new PipelineExecutionOutput(actual, null, null,
                    new VerificationReport(true, 0, 0, 0, 0, 0, List.of(), List.of()), "trace", actual);
            var result = service.score("case-01", "quality", new EvalScoringService.CaseMetadata("quality", null),
                    checklist, expected, output, new SemanticGrader.Grade(Set.of(), Set.of(), Set.of()));
            assertThat(result.scores().get("photo_quality_accuracy")).isEqualTo(List.of().equals(answer.value()) ? 1.0 : 0.0);
        }
    }

    @Test
    void acceptsEquivalentWordingOnlyWithMatchingNumbersAndAnAffirmativeGrade() throws Exception {
        var checklist = conditionalChecklist();
        var service = new EvalScoringService(null, null, new ChecklistEngine(), null, null, null, null, null);
        var expected = new FilledChecklist(Map.of("gate", filled("yes"), "slot", filled(Map.of("close", List.of("a.jpg"))),
                "meter", filled("approx. 38 degrees")), List.of());
        for (String prediction : List.of("Approximately 38° (homeowner estimate).", "Approximately 38.5°")) {
            var answers = new java.util.HashMap<>(expected.items());
            answers.put("meter", filled(prediction));
            var output = new PipelineExecutionOutput(new FilledChecklist(answers, List.of()), null, null,
                    new VerificationReport(true, 0, 0, 0, 0, 0, List.of(), List.of()), null, null);
            var result = service.score("case-01", "core", new EvalScoringService.CaseMetadata("core", null),
                    checklist, expected, output, new SemanticGrader.Grade(Set.of("meter"), Set.of(), Set.of()));
            assertThat(result.scores().get("freetext_accuracy")).isEqualTo(prediction.contains("38°") ? 1.0 : 0.0);
        }
        assertThat(SemanticGrader.preservesNumbers("1EMH123456", "1EMH123465")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("1.8.0", "2.8.0")).isFalse();
    }

    @Test
    void convertsOnlyExplicitCompatibleMeasurementsAndKeepsExactIdentifiers() {
        assertThat(SemanticGrader.preservesNumbers("90 cm × 2.00 m", "900 mm by 200 cm")).isTrue();
        assertThat(SemanticGrader.preservesNumbers("0,25 m³ and 2.5 kW", "250 L, 2500 W")).isTrue();
        assertThat(SemanticGrader.preservesNumbers("1.2 kWh", "1200 Wh")).isTrue();
        assertThat(SemanticGrader.preservesNumbers("2 m", "2 cm")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("2 m²", "2 m")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("8 kWp", "8 kW")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("1.8.0", "1.8 m")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("00190", "190")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("A002m", "A200cm")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("3 m, 3 m", "300 cm")).isFalse();
        assertThat(SemanticGrader.preservesNumbers("2 m", "-200 cm")).isFalse();
    }

    private FilledItem filled(Object value) {
        return new FilledItem(value, FillStatus.FILLED, null, null, null);
    }
}
