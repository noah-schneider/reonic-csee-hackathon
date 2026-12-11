package de.pitpath.sitevisit.checklist;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class ChecklistEngineTest {

    private final ChecklistEngine engine = new ChecklistEngine();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void validatesRepositoryTemplateAndVisualizerFill() throws Exception {
        Checklist checklist = json.readValue(Path.of("../datasets/checklist/checklist.example.en.json").toFile(), Checklist.class);
        FilledChecklist fill = json.readValue(Path.of("../visualizer/fixtures/filled.example.json").toFile(), FilledChecklist.class);

        assertThat(engine.validateChecklist(checklist)).noneMatch(issue -> "error".equals(issue.level()));
        assertThat(engine.validateFill(checklist, fill)).noneMatch(issue -> "error".equals(issue.level()));
        assertThat(engine.computeStats(checklist, fill).doneRequiredTasks()).isPositive();
    }

    @Test
    void cascadesConditionsInDisplayOrderAndCountsOnlyVisibleRequiredTasks() throws Exception {
        Checklist checklist = conditionalChecklist();
        var hidden = new FilledChecklist(Map.of("gate", filled("no"), "slot", filled(Map.of("close", List.of("a.jpg"))),
                "meter", filled("123")), List.of());
        var visible = new FilledChecklist(Map.of("gate", filled("yes"), "slot", filled(Map.of("close", List.of("a.jpg"))),
                "meter", new FilledItem(null, FillStatus.NOT_APPLICABLE, null, null, null)), List.of());

        assertThat(engine.hiddenItemIds(checklist, hidden)).containsExactlyInAnyOrder("slot", "meter");
        assertThat(engine.hiddenItemIds(checklist, visible)).isEmpty();
        ChecklistItem slot = engine.indexById(checklist).get("slot").item();
        assertThat(engine.tasksOf(slot, visible.items().get("slot"))).containsExactly(new Task("Close-up", true, true));
        assertThat(engine.computeStats(checklist, hidden).totalRequiredTasks()).isEqualTo(1);
        assertThat(engine.computeStats(checklist, visible).totalRequiredTasks()).isEqualTo(3);
        assertThat(engine.computeStats(checklist, visible).doneRequiredTasks()).isEqualTo(3);
    }

    @Test
    void rejectsExcessAttachmentsAndSignatures() throws Exception {
        FilledChecklist bad = new FilledChecklist(Map.of(
                "slot", filled(Map.of("close", List.of("a.jpg", "b.jpg"))),
                "signed", filled("Signature")), List.of());

        assertThat(engine.validateFill(conditionalChecklist(), bad)).extracting(ValidationIssue::message)
                .anyMatch(message -> message.contains("takes at most 1"))
                .anyMatch(message -> message.contains("signatures must never be filled"));
    }

    public static Checklist conditionalChecklist() throws Exception {
        return new ObjectMapper().readValue("""
                {"name":"Site visit","type":"h360Request","blocks":[
                  {"name":"Electrical","textColor":"#000","backgroundColor":"#fff","segments":[
                    {"name":"Meter","textColor":"#000","backgroundColor":"#fff","items":[
                      {"id":"gate","type":"Radio","title":"Meter present?","description":"","required":true,"isDropdown":false,
                        "parts":[{"id":"yes","text":"Yes"},{"id":"no","text":"No"}]},
                      {"id":"slot","type":"Image","title":"Meter photo","description":"",
                        "parts":[{"id":"close","title":"Close-up","description":"","required":true,"maxAttachments":1,"allowedAttachmentType":"Image"}],
                        "conditionalAction":{"action":"show","condition":{"type":"partFilled","itemId":"gate","partId":"yes","filled":true}}},
                      {"id":"meter","type":"Freetext","title":"Meter number","description":"","required":true,"rows":1,"isSingleLine":true,
                        "conditionalAction":{"action":"show","condition":{"type":"partFilled","itemId":"slot","partId":"close","filled":true}}},
                      {"id":"signed","type":"Signature","title":"Approval","description":"","required":true,"locksSegment":false,
                        "signingPersonType":"Customer"}
                    ]}
                  ]}
                ]}
                """, Checklist.class);
    }

    private static FilledItem filled(Object value) {
        return new FilledItem(value, FillStatus.FILLED, null, null, null);
    }
}
