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
import java.util.Optional;
import java.util.Set;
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
        var fill = new FilledChecklist(Map.of("gate", citedGate(), "slot",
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
        assertThat(verified.report().quotesVerified()).isEqualTo(2);
        assertThat(verified.report().quotesRepaired()).isEqualTo(2);
        assertThat(verified.report().quotesDropped()).isEqualTo(1);
        assertThat(verified.report().valid()).isTrue();
        verify(synthesizer, never()).repairItem(any(), any(), anyList(), any(), any());
    }

    @Test
    void ignoresSeparatedNumberLabelsWithoutStrippingLettersFromTheSerial() throws Exception {
        for (String id : List.of("00988321", "NR123456", "NO198732", "1EMH 00123456", "1234-5678")) {
            var verified = verifyDocumentNumber(id, "Nr.: " + id);
            assertThat(verified.items().get("meter").status()).isEqualTo(FillStatus.FILLED);
            assertThat(verified.items().get("meter").value()).isEqualTo(id);
            assertThat(verified.flags()).isEmpty();
        }
        assertThat(verifyDocumentNumber("1EMH 00123456", "Nr. 1EMH00123456")
                .items().get("meter").status()).isEqualTo(FillStatus.FILLED);
    }

    @Test
    void detectsAnIdentifierDisputedOnlyByACurrentDocument() throws Exception {
        var result = verifyDocumentNumber("12345678", "No. NR123456");
        var answer = result.items().get("meter");
        assertThat(answer.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(answer.value()).isEqualTo("NR123456");
        assertThat(answer.evidence()).containsExactlyInAnyOrder(Evidence.photo("meter.jpg"),
                Evidence.extra("extra/report.txt", "Current meter number is 12345678."));
    }

    private FilledChecklist verifyDocumentNumber(String stated, String reading) throws Exception {
        var base = context(conditionalChecklist(), Map.of(), false);
        var photo = new PhotoObservation("meter.jpg", "a", true, true, false, null, List.of(), "meter",
                List.of("close"), "Meter", List.of(), List.of(new OcrReading("meter_number", reading, true, .99)),
                List.of(), false, .99, null);
        var doc = new ExtraDocument("extra/report.txt", "document", "Current meter number is " + stated + ".");
        var context = new SynthesisContext(base.checklist(), new ImageAnalysisResult(List.of(photo), Map.of()),
                base.textResult(), base.transcript(), List.of(doc), Map.of(), Map.of(), List.of(), false, trace, null);
        var answer = new FilledItem(stated, FillStatus.FILLED, .9, List.of(Evidence.extra(doc.filename(), doc.text())), null);
        var proposal = new FilledChecklist(Map.of("gate", citedGate(), "slot",
                filled(Map.of("close", List.of("meter.jpg"))), "meter", answer), List.of());
        return verifier.verify(proposal, context, List.of(PHOTO), synthesizer, trace).checklist();
    }

    @Test
    void comparesShortIdentifierRepliesOnlyWhenTheSourceResolvesTheSubject() throws Exception {
        var template = conditionalChecklist();
        var photo = new PhotoObservation("meter.jpg", "a", true, true, false, null, List.of(), "meter",
                List.of("close"), "Meter", List.of(), List.of(new OcrReading("Meter serial above dial", "AB123456", true, .99)),
                List.of(), false, .99, null);
        var answer = new FilledItem("AB123456", FillStatus.FILLED, .9, List.of(Evidence.photo("meter.jpg")), null);
        var fill = new FilledChecklist(Map.of("gate", citedGate(), "slot",
                filled(Map.of("close", List.of("meter.jpg"))), "meter", answer), List.of());
        var reply = "It says AB456789.";
        var transcript = new TranscriptDocument("Visit", List.of(new TranscriptSegment(0, "Owner", reply),
                new TranscriptSegment(2, "Installer", "Yes, there is a meter.")));
        for (String topic : List.of("Existing meter identifier", "Meter cabinet number", "Customer number")) {
            for (boolean withdrawn : List.of(false, true)) {
                var claim = new TextClaim(topic, "AB456789", "Owner", "transcript", 0, null,
                        reply, withdrawn, false, false);
                var ctx = new SynthesisContext(template, new ImageAnalysisResult(List.of(photo), Map.of()),
                        new TextExtractionResult(List.of(), Map.of(), List.of(claim), List.of(), Map.of()), transcript,
                        List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
                var result = verifier.verify(fill, ctx, List.of(PHOTO), synthesizer, trace).checklist().items().get("meter");
                boolean dispute = !withdrawn && topic.equals("Existing meter identifier");
                assertThat(result.status()).isEqualTo(dispute ? FillStatus.CONFLICT : FillStatus.FILLED);
                assertThat(result.value()).isEqualTo("AB123456");
                if (dispute) assertThat(result.evidence()).contains(Evidence.transcript(0, reply));
            }
        }
    }

    @Test
    void requiresAnExplicitAbsenceDecisionBeforeClosingAManualReview() throws Exception {
        var ctx = context(conditionalChecklist(), Map.of(), false);
        var pending = new FilledItem(null, FillStatus.NEEDS_HUMAN, null,
                List.of(Evidence.transcript(0, "I have the bill.")), "Is a meter documented?");
        var fill = new FilledChecklist(Map.of("gate", pending), List.of());
        for (boolean absent : List.of(false, true)) {
            var review = new ChecklistSynthesizer.EvidenceReview(Set.of(), Set.of(), Set.of(),
                    Map.of(), Set.of(), absent ? Set.of("gate") : Set.of());
            when(synthesizer.review(any(), anyMap(), any(), any())).thenReturn(Optional.of(review));
            var gate = verifier.verify(fill, ctx, List.of(), synthesizer, trace).checklist().items().get("gate");
            assertThat(gate.status()).isEqualTo(absent ? FillStatus.MISSING : FillStatus.NEEDS_HUMAN);
            assertThat(gate.evidence()).isEqualTo(pending.evidence());
        }
    }

    @Test
    void aConflictLosingItsOnlyQuoteCannotRemainConfirmed() throws Exception {
        var proposed = new FilledItem("yes", FillStatus.CONFLICT, null, List.of(
                Evidence.photo("meter.jpg"), Evidence.transcript(1, "Nothing is installed.")), "Disagreement");
        var verified = verifier.verify(new FilledChecklist(Map.of("gate", proposed), List.of()),
                context(conditionalChecklist(), Map.of(), true), List.of(PHOTO), synthesizer, trace);
        assertThat(verified.checklist().items().get("gate").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(verified.checklist().items().get("gate").value()).isNull();
        assertThat(verified.report().quotesDropped()).isOne();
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
        when(synthesizer.repairItem(any(), any(), anyList(), eq(context), eq(trace))).thenReturn(citedGate());
        var result = verifier.verify(new FilledChecklist(Map.of("gate", filled("invalid")), List.of()),
                context, List.of(), synthesizer, trace);
        assertThat(result.checklist().items().get("gate").value()).isEqualTo("yes");
        assertThat(result.report().itemsRepaired()).isEqualTo(1);
    }

    private SynthesisContext context(Checklist checklist, Map<String, FilledItem> locked, boolean withOcr) {
        var transcript = new TranscriptDocument("Visit", List.of(
                new TranscriptSegment(0, "Homeowner", "I have the bill."),
                new TranscriptSegment(7, "Homeowner", "The meter number is 1EMH999999."),
                new TranscriptSegment(12, "Installer", "Yes, there is a meter.")));
        var photo = new PhotoObservation("meter.jpg", "a", true, true, false, null, List.of(), "electricity_meter",
                List.of("close"), "Meter", List.of(), List.of(new OcrReading("meter_serial_number", "1EMH123456", true, .99)),
                List.of(), false, .99, null);
        return new SynthesisContext(checklist, new ImageAnalysisResult(withOcr ? List.of(photo) : List.of(), Map.of()),
                new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of()), transcript,
                List.of(new ExtraDocument("extra/note.txt", "document", "Original bill, here.")), locked,
                Map.of(), List.of(), false, trace, event -> {});
    }

    @Test
    void unverifiedAnswersCannotRevealDependentFields() throws Exception {
        var context = context(conditionalChecklist(), Map.of(), true);
        var proposed = new FilledChecklist(Map.of("gate", filled("yes"),
                "slot", filled(Map.of("close", List.of("meter.jpg")))), List.of());
        var result = verifier.verify(proposed, context, List.of(PHOTO), synthesizer, trace);
        assertThat(result.checklist().items()).containsOnlyKeys("gate");
        assertThat(result.checklist().items().get("gate").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(result.checklist().items().get("gate").value()).isNull();
    }

    @Test
    void verificationKeepsPremiseSourcesAndReportsRoutesAgainstTheFinalAnswer() throws Exception {
        var context = context(conditionalChecklist(), Map.of(), false);
        var source = Evidence.transcript(2, "Yes, there is a meter.");
        var claim = new VisitEvidence.Claim(4, "Meter", "statement", "Present", source, 12.0,
                VisitEvidence.Certainty.REPORTED, null);
        context.audit().routed(Map.of("gate", List.of(claim)));
        context.audit().premiseOnly("gate", "Check the premise against meter.jpg and segment 2.");
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of(), Set.of(), Set.of())));
        var proposal = new FilledChecklist(Map.of("gate", citedGate()), List.of());
        var result = verifier.verify(proposal, context, List.of(PHOTO), synthesizer, trace);
        assertThat(result.checklist().items().get("gate").value()).isNull();
        assertThat(result.report().notes()).contains("gate: Routed claim 4 not cited.",
                "gate: Disputed premise only. Check the premise against meter.jpg and segment 2.");
    }

    @Test
    void reviewCanOnlyRetainOriginalFlagsAndRemovingAnAnswerReevaluatesConditions() throws Exception {
        var context = context(conditionalChecklist(), Map.of(), true);
        var original = new ChecklistFlag("high", "Document the meter.");
        var proposed = new FilledChecklist(Map.of("gate", citedGate(),
                "slot", filled(Map.of("close", List.of("meter.jpg")))),
                List.of(original, new ChecklistFlag("medium", "Unsupported")));
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of("slot"), Set.of(0), Set.of())));
        var result = verifier.verify(proposed, context, List.of(PHOTO), synthesizer, trace);
        assertThat(result.checklist().flags()).containsExactly(original);
        assertThat(result.checklist().items()).containsOnlyKeys("gate");
        assertThat(result.checklist().items().get("gate").value()).isNull();
        assertThat(result.report().itemsDowngraded()).isEqualTo(1);
    }

    @Test
    void aVerifiedOriginalChoiceCanSurviveOnlyWhenThePhysicalDisputeIsDismissed() throws Exception {
        var sources = List.of(Evidence.photo("meter.jpg"), Evidence.transcript(2, "Yes, there is a meter."));
        var open = new FilledItem(null, FillStatus.CONFLICT, null, sources, "Check the underlying condition.");
        var proposed = new FilledChecklist(Map.of("gate", open), List.of(new ChecklistFlag("medium", open.note())));
        when(synthesizer.reviewConflicts(any(), any(), any())).thenReturn(Optional.of(proposed));
        var ctx = context(conditionalChecklist(), Map.of(), false);
        for (boolean supported : List.of(true, false)) {
            for (boolean confirmed : List.of(true, false)) {
                doAnswer(call -> {
                    FilledChecklist candidate = call.getArgument(0);
                    Map<String, FilledItem> originals = call.getArgument(1);
                    assertThat(candidate.items().get("gate").value()).isNull();
                    assertThat(originals.get("gate").value()).isEqualTo("yes");
                    assertThat(originals.get("gate").evidence()).doesNotContain(Evidence.photo("meter.jpg"));
                    assertThat(candidate.items().get("gate").evidence()).containsAll(sources);
                    return Optional.of(new ChecklistSynthesizer.EvidenceReview(
                            Set.of("gate"), Set.of(0), confirmed ? Set.of("gate") : Set.of(), Map.of(),
                            supported ? Set.of("gate") : Set.of()));
                }).when(synthesizer).review(any(), any(), any(), any());
                var draft = new FilledChecklist(Map.of("gate", citedGate()), List.of());
                var result = verifier.verify(draft, ctx, List.of(PHOTO), synthesizer, trace);
                var item = result.checklist().items().get("gate");
                assertThat(item.status()).isEqualTo(confirmed ? FillStatus.CONFLICT
                        : supported ? FillStatus.FILLED : FillStatus.NEEDS_HUMAN);
                assertThat(item.value()).isEqualTo(supported && !confirmed ? "yes" : null);
                assertThat(result.checklist().flags()).hasSize(confirmed ? 1 : 0);
            }
        }
    }

    @Test
    void unverifiedOriginalsCannotBecomeAlternativesByBorrowingAConflictCitation() throws Exception {
        var original = new FilledItem("no", FillStatus.FILLED, null,
                List.of(Evidence.transcript(2, "No, never.")), null);
        var open = new FilledItem(null, FillStatus.CONFLICT, null, List.of(Evidence.photo("meter.jpg"),
                Evidence.transcript(2, "Yes, there is a meter.")), "Conflict");
        when(synthesizer.reviewConflicts(any(), any(), any()))
                .thenReturn(Optional.of(new FilledChecklist(Map.of("gate", open), List.of())));
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of("gate"), Set.of(), Set.of())));
        var result = verifier.verify(new FilledChecklist(Map.of("gate", original), List.of()),
                context(conditionalChecklist(), Map.of(), false), List.of(PHOTO), synthesizer, trace);
        assertThat(result.checklist().items().get("gate").value()).isNull();
    }

    @Test
    void dismissingADisputePreservesOnlyIndependentlySupportedUnchangedText() throws Exception {
        var template = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"blocks":[{"segments":[{"items":[{"id":"notes","type":"Freetext","title":"Site notes"}]}]}]}
                """, Checklist.class);
        var source = Evidence.transcript(2, "Yes, there is a meter.");
        var flagged = new FilledItem("A meter is present.", FillStatus.CONFLICT, null,
                List.of(Evidence.photo("meter.jpg"), source), "Possibly another device.");
        var withDispute = new FilledChecklist(Map.of("notes", flagged), List.of(new ChecklistFlag("medium", flagged.note())));
        when(synthesizer.reviewConflicts(any(), any(), any())).thenReturn(Optional.of(withDispute));
        for (boolean supported : List.of(true, false)) {
            when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(new ChecklistSynthesizer.EvidenceReview(
                    Set.of("notes"), Set.of(0), Set.of(), Map.of(), supported ? Set.of("notes") : Set.of())));
            for (var prior : List.of(FillStatus.FILLED, FillStatus.NEEDS_HUMAN, FillStatus.CONFLICT)) {
                for (String value : List.of("A meter is present.", "Different text")) {
                    var draft = new FilledChecklist(Map.of("notes",
                            new FilledItem(value, prior, null, List.of(source), "Reported on site.")), List.of());
                    var result = verifier.verify(draft, context(template, Map.of(), false), List.of(PHOTO), synthesizer, trace);
                    var answer = result.checklist().items().get("notes");
                    if (supported && prior == FillStatus.FILLED && value.equals(flagged.value())) {
                        assertThat(answer.status()).isEqualTo(FillStatus.FILLED);
                        assertThat(answer.value()).isEqualTo(value);
                        assertThat(answer.note()).isEqualTo("Reported on site.");
                        assertThat(result.checklist().flags()).isEmpty();
                    } else {
                        assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
                        assertThat(answer.value()).isNull();
                    }
                }
            }
        }
    }

    @Test
    void distinguishingAConflictDoesNotAuthorizeAnUnsupportedValue() throws Exception {
        var proposed = new FilledItem("no", FillStatus.CONFLICT, null, List.of(Evidence.photo("meter.jpg"),
                Evidence.transcript(2, "Yes, there is a meter.")), "Sources disagree.");
        var fill = new FilledChecklist(Map.of("gate", proposed), List.of());
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of(), Set.of(), Set.of("gate"))));
        var result = verifier.verify(fill, context(conditionalChecklist(), Map.of(), true),
                List.of(PHOTO), synthesizer, trace);
        var answer = result.checklist().items().get("gate");
        assertThat(answer.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(answer.value()).isNull();
        assertThat(answer.evidence()).isEqualTo(proposed.evidence());
        assertThat(result.report().valid()).isTrue();
    }

    @Test
    void putsVerifiedDisagreementsBeforeRoutineRemindersWithoutLosingWarnings() throws Exception {
        var disputed = new FilledItem(null, FillStatus.CONFLICT, null, List.of(Evidence.photo("meter.jpg"),
                Evidence.transcript(2, "Yes, there is a meter.")), "Sources disagree.");
        var hazard = new ChecklistFlag("high", "Check the access hazard.");
        var finding = new ChecklistFlag("medium", disputed.note());
        var reminder = new ChecklistFlag("low", "Measure doorway.");
        var commitment = new ChecklistFlag("medium", "Confirm access with owner.");
        var fill = new FilledChecklist(Map.of("gate", disputed), List.of(hazard, commitment, reminder, finding));
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of(), Set.of(0, 1, 2, 3), Set.of("gate"))));
        var result = verifier.verify(fill, context(conditionalChecklist(), Map.of(), true),
                List.of(PHOTO), synthesizer, trace);
        assertThat(result.checklist().items().get("gate")).isEqualTo(disputed);
        assertThat(result.checklist().flags()).containsExactly(hazard, finding, commitment, reminder);
    }

    @Test
    void rejectingAValueStillShowsTheSourceOfAPremiseWarning() throws Exception {
        var ctx = context(conditionalChecklist(), Map.of(), true);
        ctx.audit().premiseOnly("gate", "Check the count (transcript segment 2, meter.jpg).");
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of(), Set.of(), Set.of())));
        var result = verifier.verify(new FilledChecklist(Map.of("gate", citedGate()), List.of()),
                ctx, List.of(PHOTO), synthesizer, trace);
        var answer = result.checklist().items().get("gate");
        assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(answer.value()).isNull();
        assertThat(answer.note()).contains("transcript segment 2", "meter.jpg");
        assertThat(answer.evidence()).doesNotContain(Evidence.photo("meter.jpg"));
    }

    @Test
    void aDismissedCheckboxDisputeCannotLeaveItsFlagBehind() throws Exception {
        var template = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"blocks":[{"segments":[{"items":[{"id":"checks","title":"Equipment","type":"Checkbox",
                    "parts":[{"id":"board","text":"Panel"}]}]}]}]}
                """, Checklist.class);
        var sources = List.of(Evidence.photo("meter.jpg"), Evidence.transcript(2, "Yes, there is a meter."));
        var disputed = new FilledItem(List.of("board"), FillStatus.CONFLICT, null, sources, "Disputed installation.");
        var fill = new FilledChecklist(Map.of("checks", disputed), List.of(new ChecklistFlag("medium", disputed.note())));
        when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                new ChecklistSynthesizer.EvidenceReview(Set.of(), Set.of(0), Set.of(),
                        Map.of("checks", Set.of("board")), Set.of())));
        var result = verifier.verify(fill, context(template, Map.of(), true), List.of(PHOTO), synthesizer, trace);
        assertThat(result.checklist().items().get("checks").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(result.checklist().flags()).isEmpty();
        assertThat(result.report().notes()).anyMatch(note -> note.contains(disputed.note()));
    }

    @Test
    void preservesJustTheSupportedCheckboxSubsetAndRechecksDependencies() throws Exception {
        var template = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"name":"House","blocks":[{"name":"Electrical","segments":[{"name":"Components","items":[
                   {"id":"checks","type":"Checkbox","title":"Equipment","parts":[
                      {"id":"board","text":"Panel"},{"id":"storage","text":"Battery"}]},
                   {"id":"details","type":"Freetext","title":"Battery details",
                    "conditionalAction":{"action":"show","condition":{"type":"partFilled","itemId":"checks",
                      "partId":"storage","filled":true}}}]}]}]}
                """, Checklist.class);
        for (boolean disputed : List.of(true, false)) {
            var sources = List.of(Evidence.photo("meter.jpg"), Evidence.transcript(2, "Yes, there is a meter."));
            var both = new FilledItem(List.of("board", "storage"), disputed ? FillStatus.CONFLICT : FillStatus.FILLED,
                    .95, sources, "Check the battery");
            var fill = new FilledChecklist(Map.of("checks", both, "details", filled("Unknown battery")), List.of());
            when(synthesizer.review(any(), any(), any(), any())).thenReturn(Optional.of(
                    new ChecklistSynthesizer.EvidenceReview(Set.of("checks"), Set.of(),
                            disputed ? Set.of("checks") : Set.of(), Map.of("checks", Set.of("board", "new")), Set.of())));
            var verified = verifier.verify(fill, context(template, Map.of(), true), List.of(PHOTO), synthesizer, trace);
            var remaining = verified.checklist().items().get("checks");
            assertThat(remaining.status()).isEqualTo(disputed ? FillStatus.CONFLICT : FillStatus.NEEDS_HUMAN);
            assertThat(remaining.value()).isEqualTo(List.of("board"));
            assertThat(remaining.evidence()).isEqualTo(sources);
            assertThat(verified.checklist().items()).doesNotContainKey("details");
            assertThat(verified.report().valid()).isTrue();
        }
    }

    @Test
    void pitch13WithholdsAnApparentAngleWithoutChangingAnInstallerMeasurement() {
        var pitch = new ChecklistItem("pitch", "Freetext", "Roof pitch", "", false, null, 1, true,
                null, null, List.of(), null, null, null, null, null);
        var roof = new ChecklistSegment("Roof", null, null, null, List.of(pitch));
        var template = new Checklist("PV", "h360Request",
                List.of(new ChecklistBlock("PV", null, null, null, List.of(roof))));
        var draft = new FilledChecklist(Map.of("pitch", new FilledItem("2", FillStatus.FILLED,
                .8, List.of(Evidence.photo(PHOTO.filename())), null)), List.of());
        var unverified = verifier.verify(draft, context(template, Map.of(), false),
                List.of(PHOTO), synthesizer, trace).checklist().items().get("pitch");
        assertThat(unverified.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(unverified.value()).isNull();
        assertThat(unverified.note()).contains("Check on site");
        assertThat(unverified.evidence()).containsExactly(Evidence.photo(PHOTO.filename()));
        var manual = filled("2°");
        var locked = context(template, Map.of("pitch", manual), false);
        assertThat(verifier.verify(draft, locked, List.of(PHOTO), synthesizer, trace)
                .checklist().items().get("pitch")).isEqualTo(manual);
    }

    @Test
    void cabinetNumberNeedsACabinetSpecificCitation() {
        var source = new FilledItem("1EMH123456", FillStatus.FILLED, .99, List.of(
                Evidence.transcript(0, "Meter number is 1EMH123456"), Evidence.photo("meter.jpg")), null);
        var meter = new PhotoObservation("meter.jpg", "a", true, true, false, null, List.of(), "electricity_meter",
                List.of(), "Open cabinet", List.of(), List.of(new OcrReading("meter_serial", "1EMH123456", true, .99)),
                List.of(), false, .99, null);
        assertThat(CabinetIdentifier.isCabinetField("Meter cabinet number")).isTrue();
        assertThat(CabinetIdentifier.isCabinetField("Meter number")).isFalse();
        assertThat(CabinetIdentifier.supported(source, List.of(meter))).isFalse();
        var documented = new FilledItem("4471 (sticker)", FillStatus.FILLED, .9, List.of(
                Evidence.transcript(0, "The electrician's sticker inside the cabinet door has the cabinet number, 4471.")), null);
        assertThat(CabinetIdentifier.supported(documented, List.of())).isTrue();
    }

    private static FilledItem citedGate() {
        return new FilledItem(" Yes ", FillStatus.FILLED, .99,
                List.of(Evidence.transcript(2, "Yes, there is a meter.")), null);
    }

    private static FilledItem filled(Object value) {
        return new FilledItem(value, FillStatus.FILLED, null, null, null);
    }
}
