package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.Trade;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.SynthesisContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.TextExtractionResult;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DecisionRoutingTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OpenAiClient client = mock(OpenAiClient.class);
    private final DecisionRouting router = new DecisionRouting(client, mock(OpenAiProperties.class),
            mock(AiResponseCache.class), json, new ChecklistEngine());
    private final TraceContext trace = TraceContext.noop();

    @Test
    void onlyOffersCurrentStatementsAndUnlockedInScopeFieldsAndReturnsOriginalSources() throws Exception {
        var context = visit();
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            String input = call.getArgument(2);
            assertThat(input).contains("Customer arrangements", "After the harvest", "Maybe", "UNDECIDED",
                            "AMBIGUOUS", "Choose the garden", "extra/plan.txt", "\"segment\":2")
                    .doesNotContain("Before the harvest", "Locked notes", "Excluded notes", "Withdrawn", "Photo only");
            return json.readTree("""
                    {"routes":[{"field":0,"statements":[1]}]}
                    """);
        });
        var routes = router.route(context, Set.of(Trade.PV), trace);
        assertThat(routes).containsOnlyKeys("plan");
        assertThat(routes.get("plan")).containsExactly(context.evidence().claims().get(2));
    }

    @Test
    void discardsPartialRoutesWhenTheIndicesAreInvalid() throws Exception {
        var context = visit();
        for (String invalid : List.of("4", "null", "-1")) {
            when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(json.readTree("""
                            {"routes":[{"field":0,"statements":[0]},{"field":0,"statements":[%s]}]}
                            """.formatted(invalid)));
            assertThat(router.route(context, Set.of(Trade.PV), trace)).isEmpty();
            assertThat(context.audit().notes(Map.of())).anyMatch(n -> n.startsWith("Decision routing failed."));
        }
    }

    @Test
    void preservesIndependentRoutesAndOnlyCountsOverlappingCitationsOnTheRightAnswer() throws Exception {
        var context = visit();
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(json.readTree("""
                    {"routes":[{"field":0,"statements":[1,2]},{"field":1,"statements":[1]},
                               {"field":0,"statements":[2]}]}
                    """));
        var routes = router.route(context, Set.of(Trade.PV), trace);
        var claim = context.evidence().claims().get(3);
        assertThat(routes).containsOnlyKeys("plan");
        assertThat(routes.get("plan")).containsExactly(claim);
        context.audit().routed(routes);
        var answer = new FilledItem("Monday", FillStatus.FILLED, null, List.of(claim.source()), null);
        assertThat(context.audit().notes(Map.of("plan", answer))).contains("plan: Routed claim 3 cited.")
                .anyMatch(n -> n.startsWith("Claim 2 omitted from routing"));
        assertThat(context.audit().notes(Map.of("other", answer))).contains("plan: Routed claim 3 not cited.");
        var different = new FilledItem("Friday", FillStatus.FILLED, null,
                List.of(Evidence.transcript(3, "Try Friday")), null);
        assertThat(context.audit().notes(Map.of("plan", different))).contains("plan: Routed claim 3 not cited.");
    }

    private SynthesisContext visit() throws Exception {
        var template = json.readValue("""
                {"blocks":[{"name":"PV","segments":[{"items":[
                  {"id":"pv","type":"Freetext","title":"Excluded notes"}]}]},
                  {"name":"Workshop","segments":[{"items":[
                  {"id":"lock","type":"Freetext","title":"Locked notes"},
                  {"id":"plan","type":"Freetext","title":"Customer arrangements"},
                  {"id":"other","type":"Freetext","title":"Installation arrangements"}]}]}]}
                """, Checklist.class);
        var lock = new FilledItem("Original", FillStatus.FILLED, null, List.of(), null);
        var raw = new SynthesisContext(template, new ImageAnalysisResult(List.of(), Map.of()),
                new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of()), null, List.of(),
                Map.of("lock", lock), Map.of(), List.of(), false, trace, null);
        var claims = new ArrayList<VisitEvidence.Claim>();
        for (String quote : List.of("Before the harvest", "Maybe", "After the harvest", "Monday")) {
            int i = claims.size();
            claims.add(new VisitEvidence.Claim(i, "Timing", "statement", quote, Evidence.transcript(i, quote),
                    (double) i, i == 1 ? VisitEvidence.Certainty.UNDECIDED : VisitEvidence.Certainty.REPORTED, null));
        }
        claims.add(new VisitEvidence.Claim(4, "Placement", "statement", "Choose the garden",
                Evidence.extra("extra/plan.txt", "There, by the garden."), null, VisitEvidence.Certainty.AMBIGUOUS, null));
        claims.add(new VisitEvidence.Claim(5, "Old", "statement", "Withdrawn", Evidence.transcript(5, "Withdrawn"),
                5.0, VisitEvidence.Certainty.SUPERSEDED, null));
        claims.add(new VisitEvidence.Claim(6, "Site", "appearance", "Photo only", Evidence.photo("site.jpg"),
                null, VisitEvidence.Certainty.OBSERVED, null));
        return raw.withEvidence(new VisitEvidence(claims, List.of(new VisitEvidence.Comparison(0, 2,
                VisitEvidence.Relation.CORRECTION, "Rescheduled"))));
    }
}
