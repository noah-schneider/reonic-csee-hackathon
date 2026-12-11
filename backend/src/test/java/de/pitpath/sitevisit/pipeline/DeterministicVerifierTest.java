package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DeterministicVerifierTest {

    private static final PhotoInput PHOTO = new PhotoInput(null, "meter.jpg", "image/jpeg", "a", () -> new byte[0], null);
    private static final PhotoInput OTHER = new PhotoInput(null, "other.jpg", "image/jpeg", "b", () -> new byte[0], null);
    private final TraceContext trace = TraceContext.noop();
    private final ChecklistSynthesizer synthesizer = mock(ChecklistSynthesizer.class);
    private final DeterministicVerifier verifier = new DeterministicVerifier(new ChecklistEngine(),
            new PipelineProperties(null, null, null, null, 2, 2, true, true, false, 1));

    @Test
    void repairsVerbatimCitationsAndKeepsTheSharpPhotoValueInAConflict() throws Exception {
        Checklist checklist = conditionalChecklist();
        var context = context(checklist, Map.of(), true);
        FilledItem cited = new FilledItem("1EMH999999", FillStatus.FILLED, .8, List.of(
                Evidence.transcript(0, "I have the bill."),
                Evidence.transcript(0, "THE METER NUMBER IS 1EMH999999"),
                Evidence.transcript(1, "The service address is made up"),
                Evidence.extra("extra/note.txt", "original   bill here")), null);
        var fill = new FilledChecklist(Map.of("gate", filled(" Yes "), "slot",
                filled(Map.of("close", List.of("fabricated.jpg", "meter.jpg", "meter.jpg", "other.jpg"))),
                "meter", cited, "signed", filled("signed")), List.of());
        var verified = verifier.verify(fill, context, List.of(PHOTO, OTHER), synthesizer, trace);

        assertThat(verified.checklist().items()).doesNotContainKey("signed");
        assertThat(verified.checklist().items().get("gate").value()).isEqualTo("yes");
        assertThat(verified.checklist().items().get("slot").value()).isEqualTo(Map.of("close", List.of("meter.jpg")));
        FilledItem actual = verified.checklist().items().get("meter");
        assertThat(actual.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(actual.value()).isEqualTo("1EMH123456");
        assertThat(actual.evidence()).containsExactlyInAnyOrder(Evidence.photo("meter.jpg"),
                Evidence.transcript(0, "I have the bill."),
                Evidence.transcript(1, "The meter number is 1EMH999999"),
                Evidence.extra("extra/note.txt", "Original bill, here"));
        assertThat(verified.report().quotesVerified()).isEqualTo(1);
        assertThat(verified.report().quotesRepaired()).isEqualTo(2);
        assertThat(verified.report().quotesDropped()).isEqualTo(1);
        assertThat(verified.report().valid()).isTrue();
        verifyNoInteractions(synthesizer);
    }

    @Test
    void appliesOperatorsAnswersBeforeEvaluatingCascadingConditions() throws Exception {
        Checklist checklist = conditionalChecklist();
        FilledItem locked = filled("No");
        var fill = new FilledChecklist(Map.of("gate", filled("yes"), "slot",
                filled(Map.of("close", List.of("meter.jpg"))), "meter", filled("1EMH123456")), List.of());
        var verified = verifier.verify(fill, context(checklist, Map.of("gate", locked), false), List.of(PHOTO), synthesizer, trace);
        assertThat(verified.checklist().items()).containsExactlyEntriesOf(Map.of("gate", locked));
    }

    @Test
    void attemptsRepairOnceAndDowngradesAnInvalidAnswer() throws Exception {
        Checklist checklist = conditionalChecklist();
        var context = context(checklist, Map.of(), false);
        when(synthesizer.repairItem(any(), any(), anyList(), eq(context), eq(trace))).thenReturn(filled("also invalid"));
        var result = verifier.verify(new FilledChecklist(Map.of("gate", filled("invalid")), List.of()),
                context, List.of(), synthesizer, trace);
        assertThat(result.checklist().items().get("gate").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(result.checklist().items().get("gate").note()).contains("not a valid option");
        assertThat(result.report().itemsDowngraded()).isEqualTo(1);
        assertThat(result.report().valid()).isTrue();
        verify(synthesizer, times(1)).repairItem(any(), any(), anyList(), eq(context), eq(trace));
    }

    @Test
    void normalizesAndRevalidatesASuccessfulRepair() throws Exception {
        Checklist checklist = conditionalChecklist();
        var context = context(checklist, Map.of(), false);
        when(synthesizer.repairItem(any(), any(), anyList(), eq(context), eq(trace))).thenReturn(filled("Yes"));
        var result = verifier.verify(new FilledChecklist(Map.of("gate", filled("invalid")), List.of()),
                context, List.of(), synthesizer, trace);
        assertThat(result.checklist().items().get("gate").value()).isEqualTo("yes");
        assertThat(result.report().itemsRepaired()).isEqualTo(1);
    }

    private SynthesisContext context(Checklist checklist, Map<String, FilledItem> locked, boolean withOcr) {
        var transcript = new TranscriptDocument("Visit", List.of(
                new TranscriptSegment(0, "Homeowner", "I have the bill."),
                new TranscriptSegment(7, "Homeowner", "The meter number is 1EMH999999."),
                new TranscriptSegment(12, "Installer", "Thanks.")));
        var photo = new PhotoObservation("meter.jpg", "a", true, false, null, List.of(), "electricity_meter",
                List.of("close"), "Meter", List.of(), List.of(new OcrReading("meter_serial_number", "1EMH123456", true, .99)),
                List.of(), false, .99, null);
        return new SynthesisContext(checklist, new ImageAnalysisResult(withOcr ? List.of(photo) : List.of(), Map.of()),
                new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of()), transcript,
                List.of(new ExtraDocument("extra/note.txt", "document", "Original bill, here.")), locked,
                Map.of(), false, trace, event -> {});
    }

    private static FilledItem filled(Object value) {
        return new FilledItem(value, FillStatus.FILLED, null, null, null);
    }
}
