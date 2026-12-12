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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpenAiEvidenceReviewerTest {

    @Test
    void keepsOriginalWarningsEvenWhenThereAreMoreThanTenAndPrioritizesHigherSeverity() {
        var warnings = new ArrayList<ChecklistFlag>();
        for (int i = 0; i < 12; i++) warnings.add(new ChecklistFlag("medium", "Inspect photo " + i));
        warnings.add(new ChecklistFlag("high", "Inspect photo 3"));
        warnings.add(new ChecklistFlag("low", "Inspect photo 3.1"));
        var result = OpenAiChecklistSynthesizer.deduplicateFlags(warnings);
        assertThat(result).hasSize(13).startsWith(warnings.get(12)).contains(warnings.get(13))
                .doesNotContain(warnings.get(3)).allMatch(warnings::contains);
    }

    @Test
    void mapsOptionIndicesWithinTheirOwnParentOnly() throws Exception {
        var client = mock(OpenAiClient.class);
        var mapper = new ObjectMapper();
        var reviewer = new OpenAiEvidenceReviewer(client, mock(OpenAiProperties.class),
                mock(AiResponseCache.class), mapper, new ChecklistEngine());
        var template = mapper.readValue("""
                {"name":"Site","blocks":[{"name":"Exterior","segments":[{"name":"Cladding","items":[
                    {"type":"Checkbox","title":"Wall","id":"wall","parts":[{"id":"a","text":"Timber"}]},
                    {"type":"Checkbox","title":"Door","id":"door","parts":[
                      {"id":"b","text":"Glass"},{"id":"c","text":"Timber"}]}]}]}]}
                """, Checklist.class);
        var ctx = new SynthesisContext(template, new ImageAnalysisResult(List.of(), Map.of()), null, null,
                List.of(), Map.of(), Map.of(), List.of(), false, TraceContext.noop(), null);
        var fill = new FilledChecklist(Map.of(
                "wall", new FilledItem(List.of("a"), FillStatus.FILLED, .8, List.of(), null),
                "door", new FilledItem(List.of("b", "c"), FillStatus.FILLED, .8, List.of(), null)), List.of());
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            var input = mapper.readTree((String) call.getArgument(2));
            assertThat(input.at("/options/2/answer").asInt()).isOne();
            assertThat(input.at("/options/2/choice").asText()).isEqualTo("Timber");
            return mapper.readTree("""
                    {"supported_answers":[0,1],"confirmed_conflicts":[],"supported_options":[2],"retained_flags":[]}
                    """);
        });
        var result = reviewer.review(fill, Map.of(), ctx, TraceContext.noop());
        assertThat(result.supportedOptions().get("wall")).isEmpty();
        assertThat(result.supportedOptions().get("door")).containsExactly("c");
    }

    @Test
    void auditsCitedDeferralsWithoutTurningUnrelatedAnswersOrProcessingFailuresIntoMissingFields() throws Exception {
        var client = mock(OpenAiClient.class);
        var mapper = new ObjectMapper();
        var reviewer = new OpenAiEvidenceReviewer(client, mock(OpenAiProperties.class),
                mock(AiResponseCache.class), mapper, new ChecklistEngine());
        var template = mapper.readValue("""
                {"blocks":[{"segments":[{"items":[
                    {"type":"Freetext","title":"Plan","id":"plan"},
                    {"type":"Freetext","title":"Cost","id":"cost"},
                    {"type":"Freetext","title":"Date","id":"date"}]}]}]}
                """, Checklist.class);
        var trace = TraceContext.noop();
        var ctx = new SynthesisContext(template, new ImageAnalysisResult(List.of(), Map.of()), null, null,
                List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
        var quote = Evidence.transcript(0, "Replace the windows.");
        var fill = new FilledChecklist(Map.of(
                "plan", new FilledItem("Replace the windows.", FillStatus.FILLED, .9, List.of(quote), null),
                "cost", new FilledItem(null, FillStatus.NEEDS_HUMAN, null, List.of(quote), "Check price."),
                "date", new FilledItem(null, FillStatus.NEEDS_HUMAN, null, List.of(), "Invalid response.")), List.of());
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            var input = mapper.readTree((String) call.getArgument(2));
            assertThat(input.path("answers")).hasSize(2);
            assertThat(input.at("/answers/1/citations/0/quote").asText()).isEqualTo(quote.quote());
            return mapper.readTree("""
                    {"supported_answers":[0],"absent_evidence":[0,1],"confirmed_conflicts":[],"supported_options":[],"retained_flags":[]}
                    """);
        });
        var result = reviewer.review(fill, Map.of(), ctx, trace);
        assertThat(result.absentEvidence()).containsExactly("cost");
        assertThat(result.supportedItems()).containsExactly("plan");
    }

    @Test
    void judgesEachOriginalWithoutBorrowingEvidenceOrAuthorizingAResolution() throws Exception {
        var client = mock(OpenAiClient.class);
        var mapper = new ObjectMapper();
        var reviewer = new OpenAiEvidenceReviewer(client, mock(OpenAiProperties.class),
                mock(AiResponseCache.class), mapper, new ChecklistEngine());
        var trace = TraceContext.noop();
        var ctx = new SynthesisContext(conditionalChecklist(), new ImageAnalysisResult(List.of(), Map.of()),
                null, null, List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
        var quote = Evidence.transcript(2, "Yes, there is a meter.");
        var source = new FilledItem("yes", FillStatus.FILLED, .8, List.of(quote), null);
        var dispute = new FilledItem(null, FillStatus.CONFLICT, null,
                List.of(Evidence.photo("counter.jpg"), Evidence.transcript(1, "There is no meter.")), "Check.");
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            var input = mapper.readTree((String) call.getArgument(2));
            assertThat(input.at("/answers/0/citations")).hasSize(2);
            assertThat(input.at("/answers/1/citations")).hasSize(1);
            assertThat(input.at("/answers/1/citations/0/quote").asText()).isEqualTo(quote.quote());
            assertThat(input.at("/answers/1/value").asText()).isEqualTo("Yes");
            return mapper.readTree("""
                    {"supported_answers":[1],"confirmed_conflicts":[1],"supported_options":[],"retained_flags":[]}
                    """);
        });
        var decisions = reviewer.review(new FilledChecklist(Map.of("gate", dispute), List.of()),
                Map.of("gate", source), ctx, trace);
        assertThat(decisions.supportedItems()).isEmpty();
        assertThat(decisions.supportedOriginals()).containsExactly("gate");
        assertThat(decisions.confirmedConflicts()).isEmpty();
    }

    @Test
    void reviewsNamedChoicesAndCitationsAndRejectsIndicesOutsideTheCandidateSet() throws Exception {
        var client = mock(OpenAiClient.class);
        var mapper = new ObjectMapper();
        var reviewer = new OpenAiEvidenceReviewer(client,
                new OpenAiProperties(null, null, null, null, null, null, null, 0, 0, null, null, true, null, null),
                mock(AiResponseCache.class), mapper, new ChecklistEngine());
        var trace = TraceContext.noop();
        var context = new SynthesisContext(conditionalChecklist(), new ImageAnalysisResult(List.of(), Map.of()),
                null, new TranscriptDocument("Visit", List.of(new TranscriptSegment(0, "Owner", "Yes, a meter."))),
                List.of(), Map.of(), Map.of(), List.of(), false, trace, ignored -> {});
        var candidate = new FilledChecklist(Map.of("gate", new FilledItem("yes", FillStatus.FILLED, .99,
                List.of(Evidence.transcript(0, "Yes, a meter.")), null)), List.of(new ChecklistFlag("low", "Missing photo")));
        when(client.chatJson(anyString(), anyString(), anyString(), anyString(), anyMap(), anyString(), any(), anyString(), any()))
                .thenAnswer(call -> {
                    var input = mapper.readTree((String) call.getArgument(2));
                    assertThat(input.at("/answers/0/value").asText()).isEqualTo("Yes");
                    assertThat(input.at("/answers/0/citations/0/quote").asText()).isEqualTo("Yes, a meter.");
                    return mapper.readTree("{\"supported_answers\":[0],\"confirmed_conflicts\":[0],\"retained_flags\":[]}");
                }).thenReturn(mapper.readTree("{\"supported_answers\":[0],\"confirmed_conflicts\":[],\"retained_flags\":[1]}"));
        var review = reviewer.review(candidate, Map.of(), context, trace);
        assertThat(review.supportedItems()).containsExactly("gate");
        assertThat(review.confirmedConflicts()).isEmpty();
        assertThat(review.retainedFlags()).isEmpty();
        assertThatThrownBy(() -> reviewer.review(candidate, Map.of(), context, trace))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("retained_flags");
    }
}
