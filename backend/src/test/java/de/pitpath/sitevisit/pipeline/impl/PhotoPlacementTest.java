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
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PhotoPlacementTest {
    private static final String ONE_VIEW = """
            {"placements":[{"slot":0,"documented":[0],"review":[],"supporting":[]}]}
            """;
    private final ObjectMapper json = new ObjectMapper();
    private List<ChecklistItem> fields;

    @BeforeEach
    void readTemplate() throws Exception {
        var checklist = json.readValue(Path.of("../datasets/checklist/checklist.example.en.json").toFile(), Checklist.class);
        fields = new ChecklistEngine().indexAllItems(checklist).stream().map(IndexedItem::item).toList();
    }

    @Test
    void unreadableDetailPreservesTheLayoutButCannotAuthorizeAnEarlierReading() throws Exception {
        var client = mock(OpenAiClient.class);
        when(client.visionJson(any(), any(), any(), anyList(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(json.readTree("""
                        {"usable_for_reading":false,"ocr_readings":[],"quality_defects":["print too small"]}
                        """));
        var analyzer = new OpenAiDetailOcrAnalyzer(client,
                new OpenAiProperties(null, null, null, null, null, null, null, 0, 0, null, null, true, null, null), mock(AiResponseCache.class));
        var input = new PhotoInput(null, "view.jpg", "image/jpeg", "a", () -> new byte[0], null);
        var original = view("view.jpg", true, null, "1.8.0");
        var refined = analyzer.refineWithDetailPass(input, original, "inspect", TraceContext.noop());
        assertThat(refined.usable()).isTrue();
        assertThat(refined.usableForReading()).isFalse();
        assertThat(refined.ocrReadings()).isEmpty();
        assertThat(refined.candidatePartIds()).isEqualTo(original.candidatePartIds());

        var cabinet = matching("Photos of the meter cabinet").getFirst();
        var result = new PhotoPlacement(List.of(cabinet), List.of(refined)).apply(json.readTree(ONE_VIEW), Map.of());
        assertThat(result.get(cabinet.id()).status()).isEqualTo(FillStatus.FILLED);
        assertThat(result.get(cabinet.id()).evidence()).containsExactly(Evidence.photo("view.jpg"));
    }

    @Test
    void repeatedRegistrationSlotsShareOneDecisionAndCheckRegisterAndLegibility() throws Exception {
        var meters = matching("Photo of meter 1.8.0");
        assertThat(meters).hasSize(2);
        for (var photo : List.of(view("clear", true, true, "1.8.0"), view("feed", true, true, "2.8.0"),
                view("blur", false, false, "1.8.0"), view("unverified", true, false, "1.8.0"))) {
            var placement = new PhotoPlacement(meters, List.of(photo));
            assertThat(placement.slots()).hasSize(1);
            var results = placement.apply(json.readTree(ONE_VIEW), Map.of());
            if (photo.filename().equals("feed")) {
                assertThat(results).isEmpty();
                continue;
            }
            for (var meter : meters) {
                var answer = results.get(meter.id());
                assertThat(answer.status()).isEqualTo(photo.filename().equals("clear") ? FillStatus.FILLED : FillStatus.NEEDS_HUMAN);
                if (photo.filename().equals("clear")) {
                    assertThat(answer.value()).isEqualTo(Map.of(meter.safeParts().getFirst().id(), List.of(photo.filename())));
                } else {
                    assertThat(answer.value()).isNull();
                    assertThat(answer.note()).contains("Retake", photo.filename());
                }
                assertThat(answer.evidence()).containsExactly(Evidence.photo(photo.filename()));
            }
        }
    }

    @Test
    void aFailedDetailShotDoesNotCloseTheSecondSlotOfAnOtherwiseValidItem() throws Exception {
        var field = matching("Photos of the current heating system").getFirst();
        var placement = new PhotoPlacement(List.of(field),
                List.of(view("wide.jpg", true, null, ""), view("detail.jpg", false, false, "")));
        var answer = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"documented":[0],"review":[],"supporting":[]},
                               {"slot":1,"documented":[],"review":[1],"supporting":[]}]}
                """), Map.of()).get(field.id());
        assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(answer.value()).isEqualTo(Map.of(field.safeParts().getFirst().id(), List.of("wide.jpg")));
        assertThat(answer.evidence()).containsExactly(Evidence.photo("wide.jpg"), Evidence.photo("detail.jpg"));
        assertThat(answer.note()).contains("Retake", "detail.jpg");
    }

    @Test
    void aWornPlateIsEvidenceButCannotCompleteAnUploadOrDisplaceAClearLayout() throws Exception {
        var field = matching("Photos of the current heating system").getFirst();
        var overview = field.safeParts().getFirst().id();
        var unreadable = new PhotoObservation("worn.jpg", "w", true, null, false, null, List.of(),
                "boiler", List.of(), "Faded label", List.of(), List.of(
                new OcrReading("Model", "uncertain", false, .2), new OcrReading("Typ", " ", true, .99)),
                List.of(), true, .95, null);
        for (var photo : List.of(unreadable, view("rejected.jpg", true, false, ""))) {
            var placement = new PhotoPlacement(List.of(field), List.of(view("wide.jpg", true, null, ""), photo));
            var answer = placement.apply(json.readTree("""
                    {"placements":[{"slot":0,"primary":[1,0],"documented":[],"review":[],"supporting":[]},
                                   {"slot":1,"documented":[],"review":[1],"supporting":[]}]}
                    """), Map.of()).get(field.id());
            assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
            assertThat(answer.value()).isEqualTo(Map.of(overview, List.of("wide.jpg")));
            assertThat(answer.note()).contains("Retake", photo.filename());
            assertThat(answer.evidence()).contains(Evidence.photo(photo.filename()), Evidence.photo("wide.jpg"));
        }
        var only = new PhotoPlacement(List.of(field), List.of(unreadable)).apply(json.readTree("""
                {"placements":[{"slot":0,"primary":[0],"documented":[],"review":[],"supporting":[]},
                               {"slot":1,"documented":[0],"review":[],"supporting":[]}]}
                """), Map.of()).get(field.id());
        assertThat(only.value()).isEqualTo(Map.of(overview, List.of("worn.jpg")));
        assertThat(only.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
    }

    @Test
    void obstructedFootingNeedsAnotherViewButDoesNotInvalidateAnIndependentClearView() throws Exception {
        var field = matching("Scaffolding area").getFirst();
        var placement = new PhotoPlacement(List.of(field),
                List.of(view("blocked.jpg", true, null, ""), view("clear.jpg", true, null, "")));
        var blocked = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"primary":[0],"documented":[],"review":[],"supporting":[]}],
                 "obstruction":[0]}
                """), Map.of()).get(field.id());
        assertThat(blocked.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(blocked.value()).isNull();
        assertThat(blocked.evidence()).containsExactly(Evidence.photo("blocked.jpg"));
        var other = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"primary":[0,1],"documented":[],"review":[],"supporting":[]}],
                 "obstruction":[0]}
                """), Map.of()).get(field.id());
        assertThat(other.status()).isEqualTo(FillStatus.FILLED);
        assertThat(other.value()).isEqualTo(Map.of(field.safeParts().getFirst().id(), List.of("clear.jpg")));
        assertThat(other.evidence()).contains(Evidence.photo("blocked.jpg"), Evidence.photo("clear.jpg"));
    }

    @Test
    void readsARegisterInTheOcrLabelButNeverMovesItToAnotherRegister() throws Exception {
        var field = matching("Photo of meter 1.8.0").getFirst();
        for (String code : List.of("1.8.0", "2.8.0")) {
            var readings = List.of(new OcrReading("Meter serial", "ABC9670", true, 1),
                    new OcrReading("Register " + code, "463.2 kWh", true, 1));
            var photo = new PhotoObservation("device", "a", true, true, false, null, List.of(),
                    "meter", List.of(), "Display", List.of(), readings, List.of(), false, .99, null);
            var answers = new PhotoPlacement(List.of(field), List.of(photo)).apply(json.readTree(ONE_VIEW), Map.of());
            if (code.equals("1.8.0")) assertThat(answers.get(field.id()).status()).isEqualTo(FillStatus.FILLED);
            else assertThat(answers).isEmpty();
        }
    }

    @Test
    void acceptsLocalizedMeterLabelsAndGroupedDigitsButNeverAnIncompleteReading() throws Exception {
        var field = matching("Photo of meter 1.8.0").getFirst();
        for (var entry : Map.of("Messnummer", "001'234.6 kWh", "Zähler-Nr.", "1’200’345,7 kWh",
                "meter_no", "123 456 kWh", "Zähler Nummer", "1'23 kWh", "Kundennummer", "123 kWh").entrySet()) {
            var readings = List.of(new OcrReading(entry.getKey(), "T97A501", true, 1),
                    new OcrReading("Register", "1.8.0", true, 1), new OcrReading("LCD", entry.getValue(), true, 1));
            var photo = new PhotoObservation("display.jpg", "a", true, true, false, null, List.of(),
                    "meter", List.of(), "Display", List.of(), readings, List.of(), false, .99, null);
            var item = new PhotoPlacement(List.of(field), List.of(photo)).apply(json.readTree(ONE_VIEW), Map.of()).get(field.id());
            boolean incomplete = entry.getValue().equals("1'23 kWh") || entry.getKey().equals("Kundennummer");
            assertThat(item.status()).as(entry.toString()).isEqualTo(incomplete ? FillStatus.NEEDS_HUMAN : FillStatus.FILLED);
        }
        var tariff = view("tariff", true, true, "1.8.1");
        assertThat(new PhotoPlacement(List.of(field), List.of(tariff)).apply(json.readTree(ONE_VIEW), Map.of())).isEmpty();
    }

    @Test
    void aWeakerCopyOfTheSameAngleDoesNotReopenAConfirmedOverview() throws Exception {
        var field = matching("Photos of the meter cabinet").getFirst();
        var stats = new PixelStats(256, 256, 80, 120, "abcd", false, false, "direct", false);
        var weaker = new PhotoObservation("copy", "b", true, null, false, null, List.of(),
                "cabinet", List.of(), "Overview", List.of(), List.of(), List.of(), false, .8, stats);
        var placement = new PhotoPlacement(List.of(field), List.of(view("direct", true, null, ""), weaker));
        var answer = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"documented":[0],"review":[1],"supporting":[]}]}
                """), Map.of()).get(field.id());
        assertThat(answer.status()).isEqualTo(FillStatus.FILLED);
        assertThat(answer.value()).isEqualTo(Map.of(field.safeParts().getFirst().id(), List.of("direct")));
        assertThat(answer.evidence()).containsExactly(Evidence.photo("direct"), Evidence.photo("copy"));
    }

    @Test
    void doesNotMixRegistersSerialsOrMeterConstantsIntoOneReading() throws Exception {
        var field = matching("Photo of meter 1.8.0").getFirst();
        var serial = new OcrReading("Meter serial", "A456", true, 1);
        var register = new OcrReading("Register", "1.8.0", true, 1);
        var energy = new OcrReading("Reading", "15.5 kWh", true, 1);
        for (var readings : List.of(
                List.of(serial, register, new OcrReading("Constant", "1000 imp/kWh", true, 1)),
                List.of(serial, register, energy, new OcrReading("Register", "2.8.0", true, 1)),
                List.of(serial, register, energy, new OcrReading("Meter number", "B123", true, 1)),
                List.of(register, energy, new OcrReading("Meter serial", "B?23", true, 1)))) {
            var photo = new PhotoObservation("display.jpg", "a", true, true, false, null, List.of(),
                    "meter", List.of(), "Display", List.of(), readings, List.of(), false, .99, null);
            var answer = new PhotoPlacement(List.of(field), List.of(photo)).apply(json.readTree(ONE_VIEW), Map.of());
            assertThat(answer.get(field.id()).status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        }
    }

    @Test
    void keepsPrincipalAnglesWhenTheSameFrameAlsoDocumentsAnotherSubject() throws Exception {
        var field = matching("Photos of the current heating system").getFirst();
        var overview = field.safeParts().getFirst().id();
        var plate = field.safeParts().getLast().id();
        var wide = new PhotoObservation("wide.jpg", "a", true, null, false, null, List.of(),
                "boiler", List.of(overview), "Boiler", List.of(), List.of(), List.of(), false, .99, null);
        var side = new PhotoObservation("side.jpg", "b", true, null, false, null, List.of(),
                "boiler", List.of(overview, plate), "Second view", List.of(),
                List.of(new OcrReading("Model", "XY-205", true, .99)), List.of(), false, .99, null);
        var placement = new PhotoPlacement(List.of(field), List.of(wide, side));
        var result = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"primary":[0,1],"documented":[],"review":[],"supporting":[]},
                               {"slot":1,"primary":[],"documented":[1],"review":[],"supporting":[]}]}
                """), Map.of());
        var answer = result.get(field.id());
        assertThat(answer.status()).isEqualTo(FillStatus.FILLED);
        assertThat(answer.value()).isEqualTo(Map.of(overview, List.of("wide.jpg", "side.jpg"), plate, List.of("side.jpg")));
    }

    @Test
    void principalViewsStillRequireValidSelectionsAndLegibleReadings() throws Exception {
        var meter = matching("Photo of meter 1.8.0").getFirst();
        var placement = new PhotoPlacement(List.of(meter), List.of(view("blur.jpg", true, false, "1.8.0")));
        String primary = ONE_VIEW.replace("\"documented\":[0]", "\"primary\":[0],\"documented\":[]");
        var answer = placement.apply(json.readTree(primary), Map.of()).get(meter.id());
        assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
        assertThat(answer.value()).isNull();
        for (String invalid : List.of(primary.replace("[0]", "[2]"),
                primary.replace("\"documented\":[]", "\"documented\":[0]"))) {
            assertThatThrownBy(() -> placement.apply(json.readTree(invalid), Map.of())).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void keepsIncidentalViewsAsCitationsWhenBothSlotsHaveTheirOwnPhoto() throws Exception {
        var field = matching("Photos of the current heating system").getFirst();
        var overview = field.safeParts().getFirst().id();
        var plate = field.safeParts().getLast().id();
        var purposeMade = new PhotoObservation("boiler.jpg", "a", true, null, false, null, List.of(),
                "boiler", List.of(overview), "Boiler", List.of(), List.of(), List.of(), false, .99, null);
        var placement = new PhotoPlacement(List.of(field), List.of(purposeMade,
                view("plate.jpg", true, true, "1.8.0"), view("failed.jpg", false, false, "1.8.0")));
        var answer = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"documented":[0,1],"review":[2],"supporting":[]},
                               {"slot":1,"documented":[1],"review":[],"supporting":[]}]}
                """), Map.of()).get(field.id());
        assertThat(answer.status()).isEqualTo(FillStatus.FILLED);
        assertThat(answer.value()).isEqualTo(Map.of(overview, List.of("boiler.jpg"), plate, List.of("plate.jpg")));
        assertThat(answer.evidence()).contains(Evidence.photo("failed.jpg"));
    }

    @Test
    void supportingEvidenceCannotFillARequestedViewOrDisplaceADirectPhoto() throws Exception {
        var field = matching("Photos of the meter cabinet").getFirst();
        var placement = new PhotoPlacement(List.of(field), List.of(
                view("cabinet.jpg", true, null, ""), view("hallway.jpg", true, null, "")));
        var draft = placement.apply(json.readTree(ONE_VIEW), Map.of());
        var context = """
                {"placements":[{"slot":0,"documented":[],"review":[],"supporting":[1]}]}
                """;
        var missing = placement.apply(json.readTree(context), draft).get(field.id());
        assertThat(missing.status()).isEqualTo(FillStatus.MISSING);
        assertThat(missing.value()).isNull();
        assertThat(missing.evidence()).containsExactly(Evidence.photo("hallway.jpg"));
        var pending = Map.of(field.id(), new FilledItem(null, FillStatus.NEEDS_HUMAN, null,
                List.of(Evidence.photo("hallway.jpg")), "Possibly in the hallway"));
        for (String decision : List.of(context, context.replace("[1]", "[]"))) {
            var absent = placement.apply(json.readTree(decision), pending).get(field.id());
            assertThat(absent.status()).isEqualTo(FillStatus.MISSING);
            assertThat(absent.value()).isNull();
        }

        var both = context.replaceFirst("\\[\\]", "[0]");
        var complete = placement.apply(json.readTree(both), draft).get(field.id());
        assertThat(complete.status()).isEqualTo(FillStatus.FILLED);
        assertThat(complete.value()).isEqualTo(draft.get(field.id()).value());
        assertThat(complete.evidence()).containsExactly(Evidence.photo("cabinet.jpg"), Evidence.photo("hallway.jpg"));
        assertThatThrownBy(() -> placement.apply(json.readTree(both.replace("[1]", "[0]")), draft))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void distinguishesAnUncertainLocationFromAnUnusableView() throws Exception {
        var field = matching("Wall penetration, inside").getFirst();
        for (boolean usable : List.of(true, false)) {
            var placement = new PhotoPlacement(List.of(field), List.of(view("wall.jpg", usable, null, "1.8.0")));
            var answer = placement.apply(json.readTree("""
                    {"placements":[{"slot":0,"documented":[],"review":[0],"supporting":[]}]}
                    """), Map.of()).get(field.id());
            assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
            assertThat(answer.note()).contains(usable ? "Confirm" : "Retake", "wall.jpg");
            assertThat(answer.evidence()).containsExactly(Evidence.photo("wall.jpg"));
            if (usable) assertThat(answer.value()).isNotNull();
            else assertThat(answer.value()).isNull();
        }
    }

    @Test
    void keepsFailedRetakesInEvidenceWithoutDowngradingACompleteReading() throws Exception {
        var field = matching("Photo of meter 1.8.0").getFirst();
        var placement = new PhotoPlacement(List.of(field), List.of(view("partial", true, false, "1.8.0"),
                view("clear", true, true, "1.8.0"), view("glare", false, false, "1.8.0")));
        var answer = placement.apply(json.readTree("""
                {"placements":[{"slot":0,"documented":[0,1],"review":[2],"supporting":[]}]}
                """), Map.of()).get(field.id());
        assertThat(answer.status()).isEqualTo(FillStatus.FILLED);
        assertThat(answer.value()).isEqualTo(Map.of(field.safeParts().getFirst().id(), List.of("clear")));
        assertThat(answer.evidence()).contains(Evidence.photo("partial"), Evidence.photo("glare"));
    }

    @Test
    void closelyMatchingFramesAreNotIndependentCameraAngles() throws Exception {
        var field = matching("Photo quality check").getFirst();
        var stats = new PixelStats(256, 256, 80, 120, "abcd", false, false, "first", false);
        var similar = new PhotoObservation("second", "b", true, true, false, null, List.of(),
                "meter", List.of(), "Display", List.of(), List.of(), List.of(), false, .99, stats);
        var placement = new PhotoPlacement(List.of(field), List.of(view("first", true, true, "1.8.0"), similar));
        var answer = placement.apply(json.readTree("""
                {"placements":[],"glare":[],"exposure":[],"obstruction":[],"blur":[],"angle_views":[0,1],
                 "clear_glare":[0,1],"clear_exposure":[0,1],"clear_obstruction":[0,1]}
                """), Map.of()).get(field.id());
        assertThat((List<?>) answer.value()).hasSize(3);
    }

    @Test
    void quality01RequiresPositiveEvidenceAndMoreThanOneUsefulPerspective() throws Exception {
        var checks = matching("Photo quality check");
        var one = new PhotoPlacement(checks, List.of(view("one.jpg", true, null, "")));
        var result = json.readTree("""
                {"placements":[],"glare":[],"exposure":[],"obstruction":[],"blur":[],"angle_views":[0],
                 "clear_glare":[0],"clear_exposure":[0],"clear_obstruction":[]}
                """);
        for (var field : checks) {
            var answer = one.apply(result, Map.of()).get(field.id());
            assertThat(answer.status()).isEqualTo(FillStatus.NEEDS_HUMAN);
            assertThat(answer.value()).isEqualTo(List.of(field.safeParts().get(0).id(), field.safeParts().get(1).id()));
            assertThat(answer.evidence()).containsExactly(Evidence.photo("one.jpg"));
        }
        var absent = json.readTree("""
                {"placements":[],"glare":[],"exposure":[],"obstruction":[],"blur":[],"angle_views":[]}
                """);
        assertThat(one.apply(absent, Map.of()).get(checks.getFirst().id()).value()).isEqualTo(List.of());
    }

    @Test
    void clearMeterDescriptionDoesNotContradictTheObstructionCheck() throws Exception {
        var clear = new PhotoObservation("clear", "a", true, true, false, null,
                List.of("The upper breaker row is cropped; no breaker rating is legible. "
                        + "The meter number and LCD are unobstructed."),
                "meter", List.of(), "Meter", List.of(), List.of(), List.of(), false, .99, null);
        var blocked = new PhotoObservation("blocked", "b", true, true, false, null,
                List.of("The meter number is partially obstructed."),
                "meter", List.of(), "Meter", List.of(), List.of(), List.of(), false, .99, null);
        var placement = new PhotoPlacement(matching("Photo quality check"), List.of(clear, blocked));
        var checks = placement.checks(json.readTree("""
                {"glare":[],"exposure":[],"obstruction":[],"blur":[],"clear_obstruction":[0,1]}
                """));
        assertThat(checks.get("clear").confirmed()).containsExactly("obstruction");
        assertThat(checks.get("blocked").confirmed()).isEmpty();
    }

    @Test
    void quality01RejectsContradictionsAndUnrelatedOrIdenticalViews() throws Exception {
        var field = matching("Photo quality check").getFirst();
        var first = view("one.jpg", true, true, "");
        var result = json.readTree("""
                {"placements":[],"glare":[1],"exposure":[],"obstruction":[],"blur":[],"angle_views":[0,1],
                 "clear_glare":[0,1],"clear_exposure":[0,1],"clear_obstruction":[0]}
                """);
        var conflict = new PhotoPlacement(List.of(field), List.of(first, view("copy.jpg", true, true, "")));
        assertThat(conflict.checks(result).get("one.jpg").issues()).isEmpty();
        assertThat(conflict.checks(result).get("copy.jpg").issues()).containsExactly("glare");
        assertThat(conflict.checks(result).get("copy.jpg").confirmed()).containsExactly("exposure");
        assertThat(conflict.apply(result, Map.of()).get(field.id()).value()).isEqualTo(List.of(field.safeParts().get(1).id()));
        var clear = json.readTree("""
                {"placements":[],"glare":[],"exposure":[],"obstruction":[],"blur":[],"angle_views":[0,1],
                 "clear_glare":[0,1],"clear_exposure":[0,1],"clear_obstruction":[0,1]}
                """);
        for (String subject : List.of("roof", "meter", "duplicate")) {
            var other = new PhotoObservation("two.jpg", "duplicate".equals(subject) ? "a" : "b",
                    true, true, false, null, List.of(), "roof".equals(subject) ? "roof" : "meter",
                    List.of(), "Site", List.of(), List.of(), List.of(), false, .99, null);
            var pair = new PhotoPlacement(List.of(field), List.of(first, other));
            var answer = pair.apply(clear, Map.of()).get(field.id());
            assertThat((List<?>) answer.value()).hasSize("meter".equals(subject) ? 4 : 3);
            assertThat(answer.status()).isEqualTo("meter".equals(subject) ? FillStatus.FILLED : FillStatus.NEEDS_HUMAN);
        }
    }

    @Test
    void completedInspectionCanHaveNoPassingOptionsAndDamagedViewsDoNotCountAsAngles() throws Exception {
        var checks = matching("Photo quality check");
        var placement = new PhotoPlacement(checks, List.of(view("good", true, true, "1.8.0"),
                view("bad", false, false, "1.8.0")));
        var answers = placement.apply(json.readTree("""
                {"placements":[],"glare":[1],"exposure":[1],"obstruction":[1],"blur":[1],"angle_views":[0,1]}
                """), Map.of());
        for (var check : checks) {
            var answer = answers.get(check.id());
            assertThat(answer.status()).isEqualTo(FillStatus.FILLED);
            assertThat(answer.value()).isEqualTo(List.of());
            assertThat(answer.note()).contains("glare", "bad", "blur");
            assertThat(answer.evidence()).containsExactly(Evidence.photo("good"), Evidence.photo("bad"));
        }
    }

    @Test
    void invalidSelectionsCannotInventPhotosOrPartiallyApplyTheReview() {
        var placement = new PhotoPlacement(matching("Photos of the meter cabinet"), List.of(view("good", true, true, "1.8.0")));
        for (String invalid : List.of(ONE_VIEW.replace("[0]", "[1]"), ONE_VIEW.replace("[0]", "[0.5]"),
                ONE_VIEW.replace("[]", "[0]"), "{\"placements\":[]}")) {
            assertThatThrownBy(() -> placement.apply(json.readTree(invalid), Map.of())).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void project16KeepsPhotoCluesSeparateFromAnswersAndFiltersUnsafeGuesses() throws Exception {
        var garage = new PhotoObservation("garage.png", "g", true, null, false, null, List.of(),
                "roof", List.of(), "Garage", List.of("Parallel raised seams"), List.of(), List.of(), false, .91, null);
        var placement = new PhotoPlacement(List.of(), List.of(garage, view("blur.jpg", true, null, ""),
                view("unusable.jpg", false, null, "")));
        var result = json.readTree("""
                {"placements":[],"glare":[],"exposure":[],"obstruction":[],"blur":[1],"angle_views":[],
                 "project_hints":[
                   {"photo":0,"kind":"COVERING","value":"Sheet metal","clue":"Parallel raised seams across the roof."},
                   {"photo":0,"kind":"BUILDING","value":"Garage","clue":"A wide sectional door fills the front."},
                   {"photo":0,"kind":"ROOF_SHAPE","value":"Flat roof","clue":"A single continuous roof plane."},
                   {"photo":0,"kind":"OBSTACLE","value":"Vent","clue":"Pipe projecting through the surface."},
                   {"photo":0,"kind":"OBSTACLE","value":"Tree","clue":"Branches over the roof."},
                   {"photo":0,"kind":"ROOF_SHAPE","value":"2°","clue":"Perspective"},
                   {"photo":0,"kind":"ROOF_SHAPE","value":"Low roof","clue":"Slope is 2 percent or 2 degrees."},
                   {"photo":0,"kind":"UNKNOWN","value":"House","clue":"Wall"},
                   {"photo":0,"kind":"COVERING","value":"Tile","clue":""},
                   {"photo":1,"kind":"COVERING","value":"Shingles","clue":"Overlapping tabs."},
                   {"photo":2,"kind":"COVERING","value":"Tiles","clue":"Orange ridges."},
                   {"photo":3,"kind":"COVERING","value":"Tiles","clue":"Orange ridges."},
                   {"photo":"0","kind":"COVERING","value":"Tiles","clue":"Orange ridges."}
                 ]}
                """);
        var checks = placement.checks(result);
        assertThat(checks).containsOnlyKeys("garage.png", "blur.jpg", "unusable.jpg");
        assertThat(checks.get("garage.png").hints()).extracting(ProjectHint::kind)
                .containsExactlyInAnyOrder(ProjectFeature.COVERING, ProjectFeature.BUILDING, ProjectFeature.ROOF_SHAPE);
        assertThat(checks.get("blur.jpg").issues()).containsExactly("blur");
        assertThat(checks.get("blur.jpg").hints()).isEmpty();
        assertThat(checks.get("unusable.jpg").hints()).isEmpty();
        assertThat(placement.apply(result, Map.of())).isEmpty();
        assertThat(json.readValue("{\"issues\":[],\"confirmed\":[]}", SeriesCheck.class).hints()).isEmpty();
    }

    private List<ChecklistItem> matching(String title) {
        return fields.stream().filter(item -> item.title() != null && item.title().startsWith(title)).toList();
    }

    private PhotoObservation view(String name, boolean usable, Boolean readable, String register) {
        return new PhotoObservation(name, "a", usable, readable, false, null, List.of(), "meter",
                List.of("close"), "Meter", List.of(), List.of(new OcrReading("meter_number", "A1234", true, .99),
                new OcrReading("OBIS", register, true, .99), new OcrReading("Reading", "123 kWh", true, .99)),
                List.of(), false, .99, null);
    }
}
