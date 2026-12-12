package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OpenAiConflictReviewerTest {
    private static final String DISPUTE = """
            {"conflicts":[{"field":0,"effect":"DIRECT","statement":0,"photos":[0],"options":[0],
              "reason":"The owner reports no meter, but the cabinet shows one."}]}
            """;
    private final ObjectMapper json = new ObjectMapper();
    private final OpenAiClient client = mock(OpenAiClient.class);
    private final OpenAiConflictReviewer reviewer = new OpenAiConflictReviewer(client, mock(OpenAiProperties.class),
            mock(AiResponseCache.class), json, new ChecklistEngine());
    private final TraceContext trace = TraceContext.noop();
    private final FilledItem original = new FilledItem("no", FillStatus.FILLED, .9, List.of(), null);
    private final FilledChecklist draft = new FilledChecklist(Map.of("gate", original), List.of());

    @Test
    void selectsAnExistingChoiceAndAttachesTheOriginalPhotoAndVerbatimSource() throws Exception {
        respond(DISPUTE);
        var result = reviewer.reconcile(draft, visit(false, false), trace);
        var answer = result.items().get("gate");
        assertThat(answer.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(answer.value()).isEqualTo("yes");
        assertThat(answer.evidence()).containsExactly(Evidence.photo("counter.jpg"),
                Evidence.transcript(0, "There is no meter here."));
        assertThat(result.flags()).containsExactly(new ChecklistFlag("medium", answer.note()));
        assertThat(draft.items().get("gate").value()).isEqualTo("no");
    }

    @Test
    void keepsDocumentEvidenceIdentifiableAndDoesNotInventFreeText() throws Exception {
        respond(DISPUTE.replace("\"statement\":0", "\"statement\":1"));
        var result = reviewer.reconcile(draft, visit(false, false), trace);
        assertThat(result.items().get("gate").evidence())
                .contains(Evidence.extra("extra/report.txt", "No meter on this site."));
    }

    @Test
    void ignoresWithdrawnStatementsAndNeverReopensLockedAnswers() throws Exception {
        respond(DISPUTE);
        assertThat(reviewer.reconcile(draft, visit(true, false), trace)).isSameAs(draft);
        verifyNoInteractions(client);
        assertThat(reviewer.reconcile(draft, visit(false, true), trace)).isEqualTo(draft);
    }

    @Test
    void aCorrectionToOneFactDoesNotSilenceAnIndependentDisputeInTheSameTurn() throws Exception {
        var base = visit(false, false);
        var transcript = new TranscriptDocument("Visit", List.of(
                new TranscriptSegment(1, "Owner", "The shed is 4 metres wide. There is no meter here."),
                new TranscriptSegment(2, "Owner", "Sorry, 5 metres wide.")));
        var old = new TextClaim("Width", "4 m", "Owner", "transcript", 0, null,
                "The shed is 4 metres wide.", true, false, false);
        var context = new SynthesisContext(base.checklist(), base.imageResult(),
                new TextExtractionResult(List.of(), Map.of(), List.of(old), List.of(), Map.of()), transcript,
                List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
        assertThat(context.superseded(Evidence.transcript(0, ""))).isFalse();
        for (String quote : List.of("4 metres", "Wrong statement", " ", "There is no meter here.")) {
            respond(DISPUTE.replace("\"reason\":", "\"quote\":\"" + quote + "\",\"reason\":"));
            var result = reviewer.reconcile(draft, context, trace);
            if (quote.startsWith("There")) {
                var disputed = result.items().get("gate");
                assertThat(disputed.status()).isEqualTo(FillStatus.CONFLICT);
                assertThat(disputed.evidence()).containsExactly(Evidence.photo("counter.jpg"), Evidence.transcript(0, quote));
            } else {
                assertThat(result).isEqualTo(draft);
            }
        }
    }

    @Test
    void malformedOrOverlappingDecisionsCannotPartiallyRewriteTheVisit() throws Exception {
        for (String invalid : List.of(DISPUTE.replace("\"options\":[0]", "\"options\":[2]"),
                DISPUTE.replace("\"options\":[0]", "\"options\":[0,1]"),
                DISPUTE.replace("\"photos\":[0]", "\"photos\":[1]"), DISPUTE.replace("\"field\":0", "\"field\":1"),
                DISPUTE.replace("\"statement\":0", "\"statement\":3"),
                DISPUTE.replace("}]}", "},{\"field\":0,\"statement\":0,\"photos\":[0],\"options\":[0],\"reason\":\"Again\"}]}"))) {
            respond(invalid);
            assertThat(reviewer.reconcile(draft, visit(false, false), trace)).isSameAs(draft);
        }
    }

    @Test
    void keepsIndependentOptionsAndPlacesTheDisputeOnTheSpecificField() throws Exception {
        var template = json.readValue("""
                {"name":"Workshop","blocks":[{"name":"Services","segments":[{"name":"Access","items":[
                  {"id":"notes","type":"Freetext","title":"Other observations"},
                  {"id":"doors","type":"Checkbox","title":"Door materials",
                   "parts":[{"id":"wood","text":"Timber"},{"id":"metal","text":"Metal"}]}
                ]}]}]}
                """, Checklist.class);
        var base = visit(false, false);
        var pictures = List.of("shed", "garage").stream().map(name -> new PhotoObservation(name, name,
                true, null, false, null, List.of(), "door", List.of(), name, List.of(), List.of(), List.of(),
                false, .9, null)).toList();
        var statement = new TranscriptSegment(0, "Owner", "All doors are timber.");
        var context = new SynthesisContext(template, new ImageAnalysisResult(pictures, Map.of()), base.textResult(),
                new TranscriptDocument("Visit", List.of(statement)), List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
        var input = new FilledChecklist(Map.of(
                "notes", new FilledItem("Metal door", FillStatus.CONFLICT, .9, List.of(Evidence.photo("garage")), null),
                "doors", new FilledItem(List.of("wood"), FillStatus.FILLED, .9, List.of(), null)), List.of());
        respond("""
                {"conflicts":[
                    {"field":0,"effect":"DIRECT","statement":0,"photos":[0,1],"options":[],"reason":"Metal visible"},
                    {"field":1,"effect":"DIRECT","statement":0,"photos":[1,0],"options":[0,1],"reason":"Both materials visible"}]}
                """);
        var result = reviewer.reconcile(input, context, trace);
        var doors = result.items().get("doors");
        assertThat(doors.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(doors.value()).isEqualTo(List.of("wood", "metal"));
        assertThat(doors.evidence()).containsExactly(Evidence.photo("garage"), Evidence.photo("shed"),
                Evidence.transcript(0, statement.text()));
        assertThat(result.items().get("notes").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(result.flags()).hasSize(1);
    }

    @Test
    void findsNewFreeTextDisputesWithoutAuthorizingNewProseOrTouchingLocks() throws Exception {
        var template = json.readValue("""
                {"name":"Site","blocks":[{"name":"Exterior","segments":[{"name":"Entrance","items":[
                    {"type":"Freetext","title":"Gate colour","id":"colour"}]}]}]}
                """, Checklist.class);
        var base = visit(false, false);
        var texts = new TranscriptDocument("Visit", List.of(new TranscriptSegment(4, "Owner", "The gate is green.")));
        var ctx = new SynthesisContext(template, base.imageResult(), base.textResult(), texts, List.of(),
                Map.of(), Map.of(), List.of(), false, trace, null);
        respond("""
                {"conflicts":[{"field":0,"effect":"DIRECT","statement":0,"photos":[0],"options":[],"reason":"Colour differs."}]}
                """);
        for (String value : new String[]{null, "Blue"}) {
            var answer = new FilledItem(value, value == null ? FillStatus.MISSING : FillStatus.FILLED,
                    null, List.of(), null);
            var proposed = new FilledChecklist(Map.of("colour", answer), List.of());
            var result = reviewer.reconcile(proposed, ctx, trace).items().get("colour");
            assertThat(result.status()).isEqualTo(FillStatus.CONFLICT);
            assertThat(result.value()).isEqualTo(value);
            assertThat(result.evidence()).containsExactly(Evidence.photo("counter.jpg"),
                    Evidence.transcript(0, "The gate is green."));
            var locked = new SynthesisContext(template, base.imageResult(), base.textResult(), texts, List.of(),
                    Map.of("colour", answer), Map.of(), List.of(), false, trace, null);
            assertThat(reviewer.reconcile(proposed, locked, trace)).isSameAs(proposed);
        }
    }

    @Test
    void aDisputedPremiseCannotReplaceAPlanOrAddAConflictFlag() throws Exception {
        respond(premise());
        var context = visit(false, false);
        var review = reviewer.reconcile(draft, context, trace);
        var answer = review.items().get("gate");
        assertThat(answer.value()).isEqualTo(original.value());
        assertThat(answer.status()).isEqualTo(original.status());
        assertThat(answer.evidence()).isEqualTo(original.evidence());
        assertThat(answer.note()).contains("counter.jpg", "transcript segment 0", "the cabinet shows one");
        assertThat(review.flags()).isEmpty();
        assertThat(context.audit().notes(review.items())).containsExactly("gate: Disputed premise only. " + answer.note());
        var proposed = new FilledItem("no", FillStatus.CONFLICT, .9, List.of(), "Check this.");
        var result = reviewer.reconcile(new FilledChecklist(Map.of("gate", proposed), List.of()), visit(false, false), trace);
        assertThat(result.items().get("gate").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(result.items().get("gate").note()).contains("counter.jpg");
        assertThat(result.flags()).isEmpty();
    }

    private String premise() {
        return DISPUTE.replace("DIRECT", "PREMISE_ONLY").replace("\"options\":[0]", "\"options\":[]");
    }

    @Test
    void showsTheReportedChoiceAndReviewedPremiseWithoutTwoCompetingExplanations() throws Exception {
        var source = Evidence.transcript(0, "There is no meter here.");
        var reported = new FilledItem("no", FillStatus.FILLED, .8, List.of(source), "Unverified draft explanation.");
        respond(premise());
        var context = visit(false, false);
        var review = reviewer.reconcile(new FilledChecklist(Map.of("gate", reported), List.of()), context, trace);
        var answer = review.items().get("gate");
        assertThat(answer.value()).isEqualTo("no");
        assertThat(answer.evidence()).containsExactly(source);
        assertThat(answer.note()).contains("as reported", "counter.jpg").doesNotContain(reported.note());
        assertThat(context.audit().notes(review.items())).anyMatch(text -> text.contains(reported.note()));
        assertThat(review.flags()).isEmpty();
    }

    @Test
    void preservesBothPremiseSourcesInTheAuditEvenIfThereIsNoDraftAnswer() throws Exception {
        var combined = json.readTree(premise());
        var decisions = (com.fasterxml.jackson.databind.node.ArrayNode) combined.path("conflicts");
        var second = (com.fasterxml.jackson.databind.node.ObjectNode) decisions.get(0).deepCopy();
        decisions.add(second.put("statement", 1).put("reason", "The report also denies the meter."));
        respond(combined.toString());
        var context = visit(false, false);
        var blank = new FilledChecklist(Map.of(), List.of());
        assertThat(reviewer.reconcile(blank, context, trace)).isEqualTo(blank);
        assertThat(context.audit().notes(blank.items())).singleElement().asString()
                .contains("transcript segment 0", "extra/report.txt", "counter.jpg", "also denies the meter");
    }

    @Test
    void checksPremiseSourcesAndAlwaysGivesDirectEvidencePriority() throws Exception {
        for (String invalid : List.of(premise().replace("\"statement\":0", "\"statement\":99"),
                premise().replace("\"photos\":[0]", "\"photos\":[]"), DISPUTE.replace("DIRECT", "PREMISE_ONLY"))) {
            respond(invalid);
            assertThat(reviewer.reconcile(draft, visit(false, false), trace)).isSameAs(draft);
        }
        for (boolean first : List.of(true, false)) {
            var combined = json.readTree(first ? premise() : DISPUTE);
            ((com.fasterxml.jackson.databind.node.ArrayNode) combined.path("conflicts"))
                    .add(json.readTree(first ? DISPUTE : premise()).path("conflicts").get(0));
            respond(combined.toString());
            var context = visit(false, false);
            var review = reviewer.reconcile(draft, context, trace);
            assertThat(review.items().get("gate").status()).isEqualTo(FillStatus.CONFLICT);
            assertThat(review.items().get("gate").value()).isEqualTo("yes");
            assertThat(context.audit().notes(review.items())).isEmpty();
        }
    }

    @Test
    void disputedPhysicalAssuranceCanRequireReviewButCannotSelectARemedy() throws Exception {
        respond(DISPUTE.replace("DIRECT", "CONDITION"));
        assertThat(reviewer.reconcile(draft, visit(false, false), trace)).isSameAs(draft);
        respond(premise().replace("PREMISE_ONLY", "CONDITION"));
        var result = reviewer.reconcile(draft, visit(false, false), trace);
        var answer = result.items().get("gate");
        assertThat(answer.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(answer.value()).isNull();
        assertThat(answer.evidence()).containsExactly(Evidence.photo("counter.jpg"),
                Evidence.transcript(0, "There is no meter here."));
        assertThat(result.flags()).hasSize(1);
    }

    @Test
    void aNewFindingRetainsSeparatelyGroundedChoicesForIndividualVerification() throws Exception {
        var template = json.readValue("""
                {"blocks":[{"segments":[{"items":[{"id":"materials","type":"Checkbox","title":"Fence materials",
                  "parts":[{"id":"wood","text":"Timber"},{"id":"metal","text":"Metal"}]}]}]}]}
                """, Checklist.class);
        var base = visit(false, false);
        var transcript = new TranscriptDocument("Visit", List.of(
                new TranscriptSegment(1, "Owner", "The back section is timber."),
                new TranscriptSegment(2, "Owner", "There is no metal fence.")));
        var ctx = new SynthesisContext(template, base.imageResult(), base.textResult(), transcript,
                List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
        respond("""
                {"conflicts":[{"field":0,"effect":"DIRECT","statement":1,"photos":[0],"options":[1],
                  "reason":"The front fence is metal."}]}
                """);
        var source = Evidence.transcript(0, transcript.segments().getFirst().text());
        var wood = new FilledItem(List.of("wood"), FillStatus.FILLED, null, List.of(source), null);
        var proposal = new FilledChecklist(Map.of("materials", wood), List.of());
        var answer = reviewer.reconcile(proposal, ctx, trace).items().get("materials");
        assertThat(answer.value()).isEqualTo(List.of("metal", "wood"));
        assertThat(answer.evidence()).contains(source, Evidence.photo("counter.jpg"),
                Evidence.transcript(1, transcript.segments().get(1).text()));

        respond("""
                {"conflicts":[{"field":0,"effect":"DIRECT","statement":1,"photos":[0],"options":[],
                  "reason":"The front section contradicts the description."}]}
                """);
        var unresolved = reviewer.reconcile(proposal, ctx, trace).items().get("materials");
        assertThat(unresolved.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(unresolved.value()).isEqualTo(List.of("wood"));
        assertThat(unresolved.evidence()).contains(source);
    }

    @Test
    void flagsAnUnresolvableChoiceWithoutGuessingAnOption() throws Exception {
        respond(DISPUTE.replace("\"options\":[0]", "\"options\":[]"));
        var result = reviewer.reconcile(draft, visit(false, false), trace).items().get("gate");
        assertThat(result.status()).isEqualTo(FillStatus.CONFLICT);
        assertThat(result.value()).isNull();
    }

    @Test
    void anUnconfirmedDraftDisputeStaysOpenForAnOperator() throws Exception {
        respond("{\"conflicts\":[]}");
        var dispute = new FilledItem("yes", FillStatus.CONFLICT, .9, List.of(Evidence.photo("counter.jpg")), "Possibly.");
        var result = reviewer.reconcile(new FilledChecklist(Map.of("gate", dispute), List.of()), visit(false, false), trace);
        assertThat(result.items().get("gate").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
    }

    @Test
    void checksOriginalPixelsTwiceAndKeepsARealDisputeIndependentOfTheProposedValue() throws Exception {
        var config = new OpenAiProperties(null, null, null, null, null, null, null, 0, 0, null, null, true, "conflict-reader", "high");
        var cache = mock(AiResponseCache.class);
        var engine = new ChecklistEngine();
        var detector = new OpenAiConflictReviewer(client, config, cache, json, engine);
        var verifier = new OpenAiEvidenceReviewer(client, config, cache, json, engine);
        byte[] source = {4, 8, 15, 16};
        var file = new PhotoInput(null, "counter.jpg", "image/jpeg", "a", () -> source, null);
        var base = visit(false, false);
        var unseen = new PhotoObservation("counter.jpg", "a", true, null, false, null, List.of(),
                "room", List.of(), "Room overview", List.of(), List.of(), List.of(), false, .6, null);
        var context = new SynthesisContext(base.checklist(), new ImageAnalysisResult(List.of(unseen), Map.of()),
                base.textResult(), base.transcript(), base.extraDocuments(), Map.of(), Map.of(), List.of(file),
                false, trace, null);
        when(client.visionJson(anyString(), anyString(), anyString(), anyList(), eq("high"),
                anyString(), anyMap(), anyString(), eq(trace), anyString(), any())).thenAnswer(call -> {
            List<OpenAiClient.ImagePayload> photos = call.getArgument(3);
            assertThat(photos).hasSize(1);
            assertThat(photos.getFirst().bytes()).isSameAs(source);
            assertThat(photos.getFirst().filename()).isEqualTo("counter.jpg");
            String prompt = call.getArgument(2);
            assertThat(prompt).contains("There is no meter here.", "No meter on this site.");
            if ("conflict_review".equals(call.getArgument(5))) {
                assertThat((String) call.getArgument(0)).isEqualTo("conflict-reader");
                assertThat((String) call.getArgument(7)).isEqualTo("high");
                assertThat(prompt).contains("by photo index: [0]");
                return json.readTree(DISPUTE);
            }
            assertThat((String) call.getArgument(0)).isEqualTo(config.textModel());
            assertThat((String) call.getArgument(7)).isEqualTo("medium");
            assertThat(prompt).contains("counter.jpg");
            return json.readTree("""
                    {"supported_answers":[],"confirmed_conflicts":[0],"retained_flags":[0]}
                    """);
        });
        var result = detector.reconcile(draft, context, trace);
        assertThat(result.items().get("gate").status()).isEqualTo(FillStatus.CONFLICT);
        var decisions = verifier.review(result, Map.of(), context, trace);
        assertThat(decisions.confirmedConflicts()).containsExactly("gate");
        assertThat(decisions.supportedItems()).isEmpty();
        assertThat(json.valueToTree(context).has("sourcePhotos")).isFalse();
    }

    @Test
    void onlyLoadsMatchingSourcesAndPrefersDisputedPhotosWhenTheRollIsLarge() throws Exception {
        var stale = new PhotoInput(null, "counter.jpg", "image/jpeg", "different",
                () -> { throw new AssertionError("Wrong revision"); }, null);
        var observations = visit(false, false).imageResult().observations();
        assertThat(ReviewPhotos.load(List.of(stale), observations, java.util.Set.of(), false)).isEmpty();
        var pictures = java.util.stream.IntStream.range(0, 20).mapToObj(i ->
                new PhotoObservation(i + ".jpg", "hash-" + i, true, null, false, null,
                        List.of(), "other", List.of(), "Exterior", List.of(), List.of(), List.of(), false, .9, null)).toList();
        var inputs = pictures.stream().map(p -> new PhotoInput(null, p.filename(), "image/jpeg", p.sha256(),
                () -> new byte[]{1, 2}, null)).toList();
        var cited = java.util.Set.of("19.jpg");
        assertThat(ReviewPhotos.load(inputs, pictures, cited, false)).hasSize(16)
                .first().extracting(OpenAiClient.ImagePayload::filename).isEqualTo("19.jpg");
        assertThat(ReviewPhotos.load(inputs, pictures, cited, true)).extracting(OpenAiClient.ImagePayload::filename)
                .containsExactly("19.jpg");
        assertThat(ReviewPhotos.load(List.of(inputs.getFirst(), inputs.getFirst()), pictures, cited, false)).isEmpty();
    }

    private void respond(String response) throws Exception {
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(json.readTree(response));
    }

    private SynthesisContext visit(boolean locked, boolean corrected) throws Exception {
        var observation = new PhotoObservation("counter.jpg", "a", true, null, false, null, List.of(),
                "meter", List.of(), "One meter", List.of(), List.of(), List.of(), false, .9, null);
        var claim = new TextClaim("Device", "None", "Owner", "transcript", 0, null,
                "There is no meter here.", corrected, false, false);
        var transcript = new TranscriptDocument("", List.of(new TranscriptSegment(1, "Owner", claim.quote())));
        return new SynthesisContext(conditionalChecklist(), new ImageAnalysisResult(List.of(observation), Map.of()),
                new TextExtractionResult(List.of(), Map.of(), List.of(claim), List.of(), Map.of()), transcript,
                List.of(new ExtraDocument("extra/report.txt", "document", "No meter on this site.")),
                locked ? Map.of("gate", original) : Map.of(), Map.of(), List.of(), false, trace, null);
    }
}
