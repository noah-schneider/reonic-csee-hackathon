package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import de.pitpath.sitevisit.pipeline.VisitEvidence.Certainty;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Optional transport-free check of router inputs. Never consult expected answers or predict routes. */
@EnabledIfSystemProperty(named = "replay.dir", matches = ".+")
class SavedEvidenceReplayTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void serializesOnlyCurrentTextWithOriginalCitationsAndCertainty() throws Exception {
        var template = json.readValue(Path.of("../datasets/checklist/checklist.example.en.json").toFile(), Checklist.class);
        var counts = new EnumMap<Certainty, Integer>(Certainty.class);
        List<Path> reports;
        try (var files = Files.list(Path.of(System.getProperty("replay.dir")))) {
            reports = files.filter(p -> p.getFileName().toString().endsWith(".scored.json")).sorted().toList();
        }
        assertThat(reports).isNotEmpty();
        int total = 0;
        for (var report : reports) {
            JsonNode saved = json.readTree(report.toFile());
            assertThat(saved.path("verification").path("valid").asBoolean()).as(report.toString()).isTrue();
            var evidence = json.treeToValue(saved.required("evidence"), VisitEvidence.class);
            total += evidence.claims().size();
            var extracted = evidence.claims().stream().filter(c -> "transcript".equals(c.source().type()))
                    .map(c -> new TextClaim(c.subject(), c.value(), null, "transcript", c.source().segment(),
                            c.source().file(), c.source().quote(), c.certainty() == Certainty.SUPERSEDED,
                            c.certainty() == Certainty.AMBIGUOUS, c.certainty() == Certainty.UNDECIDED)).toList();
            var trace = TraceContext.noop();
            var visit = new SynthesisContext(template, new ImageAnalysisResult(List.of(), Map.of()),
                    new TextExtractionResult(List.of(), Map.of(), extracted, List.of(), Map.of()), null, List.of(),
                    Map.of(), Map.of(), List.of(), false, trace, null).withEvidence(evidence);
            var candidates = evidence.claims().stream().filter(c -> "transcript".equals(c.source().type())
                    && !visit.superseded(c.source())).toList();
            var client = mock(OpenAiClient.class);
            var router = new DecisionRouting(client, mock(OpenAiProperties.class),
                    mock(AiResponseCache.class), json, new ChecklistEngine());
            when(client.chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
                JsonNode request = json.readTree((String) call.getArgument(2));
                var statements = request.required("statements");
                assertThat(statements.size()).as(report.toString()).isEqualTo(candidates.size());
                for (int i = 0; i < statements.size(); i++) {
                    var statement = statements.get(i);
                    assertThat(statement.required("index").asInt()).isEqualTo(i);
                    var claim = candidates.get(i);
                    assertThat(statement.get("source")).isEqualTo(json.valueToTree(claim.source()));
                    assertThat(statement.required("interpretation").asText()).isEqualTo(claim.value());
                    assertThat(statement.required("certainty").asText()).isEqualTo(claim.certainty().name());
                    counts.merge(claim.certainty(), 1, Integer::sum);
                }
                return json.readTree("{\"routes\":[]}");
            });
            assertThat(router.route(visit, Set.of(), trace)).isEmpty();
            if (!candidates.isEmpty()) verify(client).chatJson(any(), any(), any(), any(), any(), any(), any(), any(), any());
        }
        System.out.printf("Saved evidence replay visits=%d claims=%d routerInputs=%s%n", reports.size(), total, counts);
    }
}
