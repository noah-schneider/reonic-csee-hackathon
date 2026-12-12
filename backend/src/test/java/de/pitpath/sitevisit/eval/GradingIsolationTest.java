package de.pitpath.sitevisit.eval;

import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.config.GradingProperties;
import de.pitpath.sitevisit.config.OpenAiProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GradingIsolationTest {
    private final OpenAiProperties pipeline = new OpenAiProperties(null, null, "writer", "reader", "ocr",
            null, null, 0, 0, null, null, true, "conflict-reader", "high");

    @Test
    void rejectsCandidateAndLegacyFixtureModelsIncludingSnapshotAliases() {
        var fixtures = Map.of("transcript", "author", "photo_check", "legacy, second");
        for (String id : new String[]{"writer", "reader", "ocr", "conflict-reader", "writer-2026-03-05", "author", "legacy", "second"}) {
            assertThatThrownBy(() -> new GradingProperties(id, "low").checkIndependent(pipeline, fixtures))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatCode(() -> new GradingProperties("gpt-5.5", "medium").checkIndependent(pipeline, fixtures))
                .doesNotThrowAnyException();
    }

    @Test
    void deterministicModeNeverAsksForASemanticVote() {
        var client = mock(OpenAiClient.class);
        var grader = new SemanticGrader(client, pipeline, new GradingProperties("off", "medium"),
                null, null, null, null);
        var grade = grader.grade("test", "visit", null, null, null, Map.of());
        assertThat(grade.matchingText()).isEmpty();
        assertThat(grade.coveredReferences()).isEmpty();
        assertThat(grade.relevantPredictions()).isEmpty();
        verifyNoInteractions(client);
    }
}
