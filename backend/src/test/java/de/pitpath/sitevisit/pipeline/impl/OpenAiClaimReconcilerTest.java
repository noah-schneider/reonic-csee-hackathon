package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import de.pitpath.sitevisit.pipeline.VisitEvidence.Relation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OpenAiClaimReconcilerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OpenAiClient client = mock(OpenAiClient.class);
    private final OpenAiClaimReconciler reconciler = new OpenAiClaimReconciler(client, mock(OpenAiProperties.class),
            mock(AiResponseCache.class), json);
    private final TraceContext trace = TraceContext.noop();

    private SynthesisContext visit() throws Exception {
        var transcript = new TranscriptDocument("Visit", List.of(
                new TranscriptSegment(9, "Installer", "It is 10 metres."),
                new TranscriptSegment(20, "Installer", "Correction, 8 metres.")));
        var claims = List.of(
                new TextClaim("Width", "10 m", "Installer", "transcript", 0, null,
                        "10 metres", false, false, false),
                new TextClaim("Width", "8 m", "Installer", "transcript", 1, null,
                        "Correction, 8 metres.", false, false, false),
                new TextClaim("Width", "4 m", "Owner", "transcript", 0, null,
                        "invented quote", false, false, false),
                new TextClaim("Width", "8 m", "Installer", "extra", null, "extra/note.txt",
                        "confirmed 8 m", false, false, false));
        var photo = new PhotoObservation("front.jpg", "a", true, true, false, null, List.of(),
                "facade", List.of(), "Front", List.of("Red door"),
                List.of(new OcrReading("Address", "004", true, .95),
                        new OcrReading("Other", "123", false, .25)), List.of(), false, .8, null);
        return new SynthesisContext(conditionalChecklist(), new ImageAnalysisResult(List.of(photo), Map.of()),
                new TextExtractionResult(List.of(), Map.of(), claims, List.of(), Map.of()), transcript,
                List.of(new ExtraDocument("extra/note.txt", "document", "They confirmed 8 m.")),
                Map.of(), Map.of(), List.of(), false, trace, null);
    }

    @Test
    void includesOnlySourceBackedClaimsAndNeverDatesAnUndatedSource() throws Exception {
        var facts = VisitEvidence.collect(visit()).claims();
        assertThat(facts).extracting(VisitEvidence.Claim::value).containsExactly("10 m", "8 m", "8 m", "Red door", "004");
        assertThat(facts.get(0).timeSeconds()).isEqualTo(9);
        assertThat(facts.get(2).source()).isEqualTo(Evidence.extra("extra/note.txt", "confirmed 8 m"));
        assertThat(facts.get(2).timeSeconds()).isNull();
        assertThat(facts.getLast().timeSeconds()).isNull();
        assertThat(facts.getLast().confidence()).isEqualTo(.95);
    }

    @Test
    void checksChronologyAndWithdrawsOnlyTheCorrectedAssertionBeforeMapping() throws Exception {
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            String input = call.getArgument(2);
            assertThat(input).doesNotContain("Meter present?", "invented quote", "123");
            return json.readTree("""
                    {"links":[
                      {"first":0,"second":3,"relation":"CONTRADICTION","reason":"Old measurement."},
                      {"first":0,"second":1,"relation":"CORRECTION","reason":"Installer corrected it."},
                      {"first":1,"second":0,"relation":"CORRECTION","reason":"Backwards."},
                      {"first":1,"second":2,"relation":"COMPLEMENTARY","reason":"Document adds context."},
                      {"first":1,"second":3,"relation":"INSUFFICIENT","reason":"No scale."}]}
                    """);
        });
        var context = visit();
        var evidence = reconciler.reconcile(context, trace);
        assertThat(evidence.comparisons()).extracting(VisitEvidence.Comparison::relation)
                .containsExactly(Relation.CORRECTION, Relation.COMPLEMENTARY, Relation.INSUFFICIENT);
        var reviewed = context.withEvidence(evidence);
        assertThat(reviewed.superseded(Evidence.transcript(0, "It is 10 metres."))).isTrue();
        assertThat(reviewed.superseded(Evidence.transcript(0, "10"))).isTrue();
        assertThat(reviewed.superseded(Evidence.transcript(0, ""))).isFalse();
        assertThat(reviewed.superseded(Evidence.transcript(0, "unrelated"))).isFalse();
        assertThat(reviewed.superseded(Evidence.transcript(1, "Correction, 8 metres."))).isFalse();
    }

    @Test
    void skipsComparisonWhenMultipleFactsShareOnePhotoCitation() throws Exception {
        var ctx = visit();
        var onlyPhoto = new SynthesisContext(ctx.checklist(), ctx.imageResult(),
                new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of()),
                null, List.of(), Map.of(), Map.of(), List.of(), false, trace, null);
        var evidence = reconciler.reconcile(onlyPhoto, trace);
        assertThat(evidence.claims()).hasSize(2);
        assertThat(evidence.comparisons()).isEmpty();
        verifyNoInteractions(client);
    }

    @Test
    void malformedLinkCannotCreateAnUnbackedClaim() throws Exception {
        when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(json.readTree("""
                {"links":[{"first":0,"second":6,"relation":"CONTRADICTION","reason":"Bad index"}]}
                """));
        var ctx = visit();
        assertThat(reconciler.reconcile(ctx, trace)).isEqualTo(VisitEvidence.collect(ctx));
    }
}
