package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.Trade;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.BlockScopeDecision;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.SynthesisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.TextExtractionResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.pipeline.PipelineModels.VisitProgress;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static de.pitpath.sitevisit.checklist.Trade.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ProjectScopeTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OpenAiClient client = mock(OpenAiClient.class);
    private final ProjectScope scope = new ProjectScope(client, mock(OpenAiProperties.class),
            mock(AiResponseCache.class), json);

    private Checklist template;

    @BeforeEach
    void readChecklist() throws Exception {
        template = json.readValue(Path.of("../datasets/checklist/checklist.example.en.json").toFile(), Checklist.class);
    }

    @Test
    void identifiesRegistrationTradesEvenWhenBothBlocksHaveTheSameHeading() {
        assertThat(template.blocks()).extracting(Trade::of).containsExactly(PV, HEAT_PUMP, PV, HEAT_PUMP);
    }

    @Test
    void skipsOnlyTheInactivePlanningAndRegistrationBlocksAndNeverCreatesSignatures() {
        var synthesizer = synthesizer(new DecisionRouting(client, mock(OpenAiProperties.class),
                mock(AiResponseCache.class), json, new ChecklistEngine()), false);
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(json.createObjectNode());
        var result = synthesizer.synthesize(visit(new BlockScopeDecision("PV", "out_of_scope", "Existing system"),
                new BlockScopeDecision("Heat pump", "in_scope", "Quote requested")));
        verify(client, times(2)).chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(result.flags()).isEmpty();
        for (var block : template.blocks()) {
            for (var segment : block.segments()) {
                for (var item : segment.items()) {
                    if (Trade.of(block) == PV && item.isFillable()) {
                        var answer = result.items().get(item.id());
                        assertThat(answer.status()).isEqualTo(FillStatus.NOT_APPLICABLE);
                        assertThat(answer.value()).isNull();
                        assertThat(answer.evidence()).isEmpty();
                    } else if (item.isFillable()) {
                        assertThat(result.items().get(item.id()).status()).isEqualTo(FillStatus.NEEDS_HUMAN);
                    } else {
                        assertThat(result.items()).doesNotContainKey(item.id());
                    }
                }
            }
        }
    }

    @Test
    void correctionDuringRoutingSkipsAllBlockCalls() {
        var progress = mock(VisitProgress.class);
        var routing = mock(DecisionRouting.class);
        when(routing.route(any(), any(), any())).thenAnswer(call -> {
            doThrow(new CancellationException()).when(progress).checkCurrent();
            return Map.of();
        });
        var writer = synthesizer(routing, true);
        assertThatThrownBy(() -> writer.synthesize(liveVisit(progress))).isInstanceOf(CancellationException.class);
        verifyNoInteractions(client);
    }

    @Test
    void newEvidenceInterruptsInFlightBlocksAndSkipsPendingOnes() {
        var progress = mock(VisitProgress.class);
        var started = new CountDownLatch(2);
        var interrupted = new CountDownLatch(2);
        var replaced = new AtomicBoolean();
        doAnswer(call -> {
            if (replaced.get()) throw new CancellationException();
            return null;
        }).when(progress).checkCurrent();
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            started.countDown();
            if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError("Missing second writer");
            replaced.set(true);
            try {
                Thread.sleep(10000);
                throw new AssertionError("Writer was not interrupted");
            } catch (InterruptedException stopped) {
                interrupted.countDown();
                throw new IllegalStateException(stopped);
            }
        });
        var writer = synthesizer(mock(DecisionRouting.class), true);
        assertThatThrownBy(() -> writer.synthesize(liveVisit(progress))).isInstanceOf(CancellationException.class);
        assertThat(interrupted.getCount()).isZero();
        verify(client, times(2)).chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    private SynthesisContext liveVisit(VisitProgress progress) {
        var v = visit();
        return new SynthesisContext(template, v.imageResult(), v.textResult(), v.transcript(), List.of(),
                Map.of(), Map.of(), List.of(), true, TraceContext.noop(), progress);
    }

    private OpenAiChecklistSynthesizer synthesizer(DecisionRouting routing, boolean repair) {
        var properties = mock(PipelineProperties.class);
        when(properties.maxSynthesisConcurrency()).thenReturn(2);
        when(properties.enableAutoRepair()).thenReturn(repair);
        var model = mock(OpenAiProperties.class);
        var cache = mock(AiResponseCache.class);
        var writer = new OpenAiBlockWriter(client, model, properties, cache, json);
        return new OpenAiChecklistSynthesizer(writer, properties, mock(OpenAiEvidenceReviewer.class),
                mock(OpenAiPhotoReviewer.class), new OpenAiConflictReviewer(client, model, cache, json, new ChecklistEngine()),
                new OpenAiClaimReconciler(client, model, cache, json), scope, routing, mock(PipelineTracer.class));
    }

    @Test
    void showsTheRoutedSourceBesideOnlyItsDestinationAndNeverFillsFromTheRouteAlone() throws Exception {
        var routing = mock(DecisionRouting.class);
        var synthesizer = synthesizer(routing, false);
        template = json.readValue("""
                {"blocks":[{"name":"Venue","segments":[{"items":[
                    {"id":"arrival","type":"Freetext","title":"Arrival instructions"},
                    {"id":"departure","type":"Freetext","title":"Departure instructions"}]}]},
                    {"name":"Materials","segments":[{"items":[
                    {"id":"order","type":"Freetext","title":"Order details"}]}]}]}
                """, Checklist.class);
        var fact = new VisitEvidence.Claim(0, "Arrival", "statement", "Enter from the west",
                de.pitpath.sitevisit.checklist.ChecklistModels.Evidence.transcript(0, "Use the west entrance"),
                0.0, VisitEvidence.Certainty.REPORTED, null);
        when(routing.route(any(), any(), any())).thenReturn(Map.of("arrival", List.of(fact)));
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            String prompt = call.getArgument(2);
            String block = prompt.split("VISIT EVIDENCE BUNDLE", 2)[0];
            if (block.contains("item_id=arrival")) {
                assertThat(block).containsSubsequence("item_id=arrival", "Use the west entrance", "item_id=departure");
                assertThat(block).containsOnlyOnce("Use the west entrance").contains("\"segment\":0", "Enter from the west");
            } else {
                assertThat(block).contains("item_id=order").doesNotContain("Use the west entrance");
            }
            return json.createObjectNode();
        });
        var visit = visit().withEvidence(new VisitEvidence(List.of(fact), List.of()));
        assertThat(synthesizer.synthesize(visit).items().values()).hasSize(3)
                .allSatisfy(item -> assertThat(item.value()).isNull());
        verify(client, times(2)).chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(visit.audit().notes(Map.of())).contains("arrival: Routed claim 0 not cited.");
    }

    @Test
    void skipsLockedBlocksAndLimitsInstructionsAndIdsToUnansweredFields() throws Exception {
        template = json.readValue("""
                {"blocks":[{"name":"Venue","segments":[{"items":[
                    {"id":"arrival","type":"Freetext","title":"Arrival instructions"},
                    {"id":"manual","type":"Image","title":"Photo"}]}]},
                    {"name":"Materials","segments":[{"items":[
                    {"id":"approved","type":"Radio","title":"Approved"}]}]}]}
                """, Checklist.class);
        var v = visit();
        var locked = new FilledItem(null, FillStatus.NOT_APPLICABLE, null, List.of(), null);
        var ctx = new SynthesisContext(template, v.imageResult(), v.textResult(), v.transcript(), List.of(),
                Map.of("manual", locked, "approved", locked), Map.of(), List.of(), false, TraceContext.noop(), null);
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            String rules = call.getArgument(1);
            String prompt = call.getArgument(2);
            assertThat(rules).contains(PlanningEvidence.RULES, "freetext_value")
                    .doesNotContain("image_slots", "radio_value", "checkbox_values");
            assertThat(prompt).contains("item_id=arrival").doesNotContain("item_id=manual", "item_id=approved");
            Map<String, Object> schema = call.getArgument(4);
            var answer = json.valueToTree(schema).at("/properties/items/items");
            assertThat(answer.at("/properties/item_id/enum")).isEqualTo(json.valueToTree(List.of("arrival")));
            assertThat(answer.get("required")).isEqualTo(json.valueToTree(List.of(
                    "item_id", "status", "freetext_value", "confidence", "evidence", "note")));
            return json.readTree("""
                    {"items":[{"item_id":"arrival","status":"missing"}]}
                    """);
        });
        var result = synthesizer(mock(DecisionRouting.class), true).synthesize(ctx);
        assertThat(result.items()).containsOnlyKeys("arrival");
        verify(client).chatJson(any(), any(), any(), eq("block_synthesis_0"), any(), any(), any(), any(), any());
        verifyNoMoreInteractions(client);
    }

    @Test
    void retriesOnlyMissingAndDuplicateIdsOnceWithoutGuessingOrOverwritingOtherFields() throws Exception {
        template = json.readValue("""
                {"blocks":[{"name":"Venue","segments":[{"items":[
                    {"id":"arrival","type":"Freetext","title":"Arrival instructions"},
                    {"id":"departure","type":"Freetext","title":"Departure instructions"},
                    {"id":"trade","type":"Freetext","title":"Work requested"},
                    {"id":"manual","type":"Freetext","title":"Operator entry"}]}]}]}
                """, Checklist.class);
        var v = visit();
        var locked = new FilledItem("Operator value", FillStatus.FILLED, null, List.of(), null);
        var claim = new VisitEvidence.Claim(0, "Work", "statement", "Request a solar quote",
                de.pitpath.sitevisit.checklist.ChecklistModels.Evidence.transcript(0, "Please quote solar."),
                0.0, VisitEvidence.Certainty.REPORTED, null);
        var visit = new SynthesisContext(template, v.imageResult(), v.textResult(), v.transcript(), List.of(),
                Map.of("manual", locked), Map.of(), List.of(), false, TraceContext.noop(), null)
                .withEvidence(new VisitEvidence(List.of(claim), List.of()));
        when(client.chatJson(any(), any(), any(), eq("block_synthesis_0"), any(), any(), any(), any(), any()))
                .thenReturn(json.readTree("""
                    {"items":[{"item_id":"arrival","status":"missing"},
                      {"item_id":"departur","status":"filled","freetext_value":"Unverified"},
                      {"item_id":"trade","status":"missing"},
                      {"item_id":"trade","status":"filled","freetext_value":"Unverified"}]}
                    """));
        when(client.chatJson(any(), any(), any(), eq("complete_missing_items"), any(), any(), any(), any(), any()))
                .thenAnswer(call -> {
                    String prompt = call.getArgument(2);
                    assertThat(prompt).contains("item_id=trade", "item_id=departure", "Please quote solar.")
                            .doesNotContain("item_id=arrival", "item_id=manual", "Unverified");
                    Map<String, Object> schema = call.getArgument(4);
                    assertThat(json.valueToTree(schema).at("/properties/answer_1/properties/item_id/enum/0")
                            .asText()).isEqualTo("trade");
                    return json.readTree("""
                        {"answer_0":{"item_id":"arrival","status":"filled","freetext_value":"Wrong field"},
                         "answer_1":{"item_id":"trade","status":"filled","freetext_value":"Solar quote",
                             "evidence":[{"type":"transcript","segment":0,"quote":"Please quote solar."}]}}
                        """);
                });
        var result = synthesizer(mock(DecisionRouting.class), true).synthesize(visit);
        verify(client, times(2)).chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(result.items()).containsOnlyKeys("arrival", "departure", "trade");
        assertThat(result.items().get("arrival").status()).isEqualTo(FillStatus.MISSING);
        assertThat(result.items().get("departure").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(result.items().get("departure").value()).isNull();
        assertThat(result.items().get("trade").value()).isEqualTo("Solar quote");
        assertThat(result.items().get("trade").evidence().getFirst().quote()).isEqualTo("Please quote solar.");
        assertThat(visit.audit().notes(result.items())).containsExactly(
                "departure: Missing or duplicate answer ID. Left for manual review.",
                "trade: Missing or duplicate answer ID. Recovered for verification.");
    }

    @Test
    void aFailedRetryKeepsSuccessfulAnswersAndMakesOmissionsVisible() throws Exception {
        template = json.readValue("""
                {"blocks":[{"name":"Venue","segments":[{"items":[
                    {"id":"arrival","type":"Freetext","title":"Arrival instructions"},
                    {"id":"departure","type":"Freetext","title":"Departure instructions"}]}]}]}
                """, Checklist.class);
        var visit = visit().withEvidence(new VisitEvidence(List.of(), List.of()));
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(json.readTree("""
                        {"items":[{"item_id":"arrival","status":"missing"}]}
                        """)).thenThrow(new IllegalStateException());
        var result = synthesizer(mock(DecisionRouting.class), true).synthesize(visit);
        verify(client, times(2)).chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(result.items().get("arrival").status()).isEqualTo(FillStatus.MISSING);
        assertThat(result.items().get("departure").status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(visit.audit().notes(result.items())).hasSize(1);
    }

    @Test
    void acceptsEchoedBlockHeadingsOnlyWhenNameAndIndexAgree() {
        var active = new BlockScopeDecision("Block 0: PV (segments: Location, Roof)", "in_scope", "Quote requested");
        var excluded = new BlockScopeDecision("Block 1: Heat pump", "out_of_scope", "No heating work");
        assertThat(scope.excluded(visit(active, excluded), TraceContext.noop())).containsExactly(HEAT_PUMP);
        for (String name : List.of("Block 0: Heat pump", "Block 42: Heat pump",
                "Block 1: Heating including Heat pump", "Block 1: PV system")) {
            var mismatched = new BlockScopeDecision(name, "out_of_scope", "Unknown block");
            assertThat(scope.excluded(visit(active, mismatched), TraceContext.noop())).isEmpty();
        }
        verifyNoInteractions(client);
    }

    @Test
    void preservesActiveAndUnknownProjectsWithoutCallingTheModel() {
        var active = new BlockScopeDecision("Wärmepumpe", "in_scope", "Quote requested");
        var excluded = new BlockScopeDecision("PV", "out_of_scope", "Existing equipment");
        assertThat(scope.excluded(visit(active, excluded), TraceContext.noop())).containsExactly(PV);
        assertThat(scope.excluded(visit(excluded), TraceContext.noop())).isEmpty();
        assertThat(scope.excluded(visit(active), TraceContext.noop())).isEmpty();
        var added = new BlockScopeDecision("Photovoltaik", "in_scope", "New request");
        assertThat(scope.excluded(visit(active, excluded, added), TraceContext.noop())).isEmpty();
        verifyNoInteractions(client);
    }

    @Test
    void resolvesOnlyUncertainTradesAndKeepsThemOpenOnMalformedOutputOrFailure() throws Exception {
        var visit = visit(new BlockScopeDecision("PV", "in_scope", "Quoted"),
                new BlockScopeDecision("Heat pump", "unclear", "Existing unit mentioned"));
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(json.readTree("{\"excluded\":[0]}"), json.readTree("{\"excluded\":[]}"),
                        json.readTree("{\"excluded\":[0,1]}"))
                .thenThrow(new IllegalStateException());
        assertThat(scope.excluded(visit, TraceContext.noop())).containsExactly(HEAT_PUMP);
        assertThat(scope.excluded(visit, TraceContext.noop())).isEmpty();
        assertThat(scope.excluded(visit, TraceContext.noop())).isEmpty();
        assertThat(scope.excluded(visit, TraceContext.noop())).isEmpty();
    }

    private SynthesisContext visit(BlockScopeDecision... decisions) {
        var extraction = new TextExtractionResult(List.of(decisions), Map.of(), List.of(), List.of(), Map.of());
        var transcript = new TranscriptDocument("", List.of(new TranscriptSegment(0, "Owner", "Please quote solar.")));
        var photos = new ImageAnalysisResult(List.of(), Map.of());
        return new SynthesisContext(template, photos, extraction, transcript, List.of(), Map.of(), Map.of(), List.of(), false,
                TraceContext.noop(), null);
    }
}
