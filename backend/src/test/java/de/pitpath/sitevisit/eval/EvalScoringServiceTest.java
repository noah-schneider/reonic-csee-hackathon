package de.pitpath.sitevisit.eval;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.assertThat;

class EvalScoringServiceTest {

    @Test
    void scoresAssertionsUsingCanonicalChoicesAndIgnoresOptionalDuplicatePhotos() throws Exception {
        var checklist = conditionalChecklist();
        var service = new EvalScoringService(null, null, new ChecklistEngine(), null, null, null, null);
        var expected = new FilledChecklist(Map.of("gate", filled("yes"), "slot", filled(Map.of("close", List.of("meter.jpg"))),
                "meter", filled("1EMH123456")), List.of());
        var actual = new FilledChecklist(Map.of("gate", filled("Yes"),
                "slot", filled(Map.of("close", List.of("meter.jpg", "optional.jpg"))),
                "meter", filled("1EMH999999")), List.of(new ChecklistFlag("medium", "Meter ID unreadable")));
        var verification = new VerificationReport(true, 0, 0, 0, 0, 0, List.of(), List.of());
        var result = new PipelineExecutionOutput(actual, null, null, verification, "trace-id");
        var assertions = new EvalScoringService.KeyAssertions(
                List.of(new EvalScoringService.KeyItem("meter", "Meter number", FillStatus.FILLED, "1EMH123456")),
                List.of(List.of("unreadable", "blur")), List.of("distractor.jpg"), List.of("optional.jpg"));
        var metadata = new EvalScoringService.CaseMetadata("photo-quality", assertions);

        var scored = service.score("case-01", "photo-quality", metadata, checklist, expected, result);

        assertThat(scored.scores()).containsEntry("key_assertion_score", 2.0 / 3)
                .containsEntry("status_accuracy", 1.0).containsEntry("slot_accuracy", 1.0)
                .containsEntry("choice_accuracy", 1.0).containsEntry("flag_recall", 1.0)
                .containsEntry("verification_valid", 1.0);
        assertThat(scored.failures()).singleElement().asString().contains("Meter number", "different value");
    }

    private FilledItem filled(Object value) {
        return new FilledItem(value, FillStatus.FILLED, null, null, null);
    }
}
