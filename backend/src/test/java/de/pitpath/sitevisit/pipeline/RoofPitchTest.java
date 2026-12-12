package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.enums.FillStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RoofPitchTest {
    private static FilledItem reading(String raw, Evidence... evidence) {
        return new FilledItem(raw, FillStatus.FILLED, .92, List.of(evidence), null);
    }

    @Test
    void pitch13DoesNotMeasureFromAnObliqueImageOrAssignAnUnstatedUnit() {
        for (var item : List.of(
                reading("2", Evidence.photo("garage.jpg")),
                reading("About 2 degrees", Evidence.photo("garage.jpg")),
                reading("2", Evidence.transcript(3, "The garage roof is flat.")),
                reading("2", Evidence.transcript(3, "It's 12 degrees.")),
                reading("2", Evidence.transcript(3, "2 °C")),
                reading("2", Evidence.transcript(3, "The outside temperature is 2 degrees.")),
                reading("2°", Evidence.transcript(3, "The roof pitch varies from 1 to 2 degrees.")),
                reading("2", Evidence.transcript(3, "2 degrees Fahrenheit")),
                reading("about 2 degrees on the garage", Evidence.transcript(3, "The slope is 2 percent.")),
                reading("35 degrees", Evidence.transcript(3, "The pitch is forty-two degrees.")),
                reading("2 degrees on the garage", Evidence.transcript(3, "It is forty two degrees.")),
                reading("flat", Evidence.photo("garage.jpg")),
                reading("2", Evidence.transcript(3, "-2°")),
                reading("2°", Evidence.extra("plan.txt", "Roof pitch is 2%.")),
                reading("2", Evidence.transcript(3, "2% or 2 degrees?")),
                reading("92", Evidence.transcript(1, "The pitch is 92 degrees.")))) {
            var result = RoofPitch.review(item, e -> true);
            assertThat(result.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
            assertThat(result.value()).isNull();
            assertThat(result.evidence()).isEqualTo(item.evidence());
            assertThat(result.note()).contains("Check on site");
        }
    }

    @Test
    void pitch13PreservesTheQuotedUnitApproximationAndActualSurface() {
        var transcript = Evidence.transcript(3, "The garage has a flat roof, about 2 degrees.");
        var bare = reading("2", transcript);
        var result = RoofPitch.review(bare, e -> true);
        assertThat(result.value()).isEqualTo("About 2°");
        assertThat(result.evidence()).containsExactly(transcript);
        assertThat(RoofPitch.review(bare, e -> false).value()).isNull();
        assertThat(RoofPitch.review(reading("2,5", Evidence.extra("plan.txt", "Dachneigung 2.5 %")), e -> true)
                .value()).isEqualTo("2,5%");
        assertThat(RoofPitch.review(reading("35 degrees", Evidence.transcript(2, "The pitch is 35 degrees.")), e -> true)
                .value()).isEqualTo("35 degrees");
        String attic = "approx. 42 degrees (measured on a rafter in the attic)";
        assertThat(RoofPitch.review(reading(attic, Evidence.transcript(3,
                "roof pitch is forty-two degrees, measured with the phone on a rafter up in the attic")),
                e -> true).value()).isEqualTo(attic);
        assertThat(RoofPitch.review(reading("32°", Evidence.transcript(3, "Die Dachneigung ist zweiunddreißig Grad.")),
                e -> true).value()).isEqualTo("32°");
        String roofs = "50 degrees on the main roof, the garage roof is flat";
        assertThat(RoofPitch.review(reading(roofs, Evidence.transcript(2, roofs)), e -> true).value()).isEqualTo(roofs);
    }
}
