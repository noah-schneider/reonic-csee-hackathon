package de.pitpath.sitevisit.upsell;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.upsell.UpsellEngine.PhotoFinding;
import de.pitpath.sitevisit.upsell.UpsellEngine.Suggestion;
import de.pitpath.sitevisit.upsell.UpsellEngine.VisitInput;
import de.pitpath.sitevisit.upsell.UpsellResponse.Localized;
import de.pitpath.sitevisit.upsell.UpsellResponse.Range;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UpsellEngineTest {

    private static final String WISHES = "3a610b58-00e9-4a9f-8250-dfde30075803";
    private static final String BUILDING = "c492d8da-7a50-4054-b0ee-6a3420847abf";
    private static final String EXISTING_PV = "0c08e347-ba0f-481b-875a-622e45450818";
    private static final String EXISTING_PV_DETAILS = "f730f804-c238-4e42-aa2e-a58745297225";
    private static final String HEMS = "b5e75f13-f2fc-4213-8877-e749616d3f8e";
    private static final String CABINET = "9e18fc3f-02f8-4064-bc94-9179ee9393de";

    private static Checklist checklist;
    private static UpsellEngine engine;

    @BeforeAll
    static void load() throws Exception {
        ObjectMapper json = new ObjectMapper();
        checklist = json.readValue(Path.of("../datasets/checklist/checklist.example.en.json").toFile(), Checklist.class);
        engine = new UpsellEngine(UpsellRules.load(json), new ChecklistEngine());
    }

    @Test
    void negatedMentionsDoNotCount() {
        assertThat(UpsellEngine.negated("And no battery for now", 7)).isTrue();
        assertThat(UpsellEngine.negated("No, I want a battery", 12)).isFalse();
        assertThat(UpsellEngine.matches(Pattern.compile("(?i)battery"), "Battery storage wanted; no heat pump.", true)).isTrue();
        assertThat(UpsellEngine.matches(Pattern.compile("heat pump"), "Battery storage wanted; no heat pump.", true)).isFalse();
    }

    @Test
    void longQuotesAreCutToTheClauseThatMatched() {
        Pattern battery = Pattern.compile("(?i)battery");
        assertThat(UpsellEngine.excerpt("I'd like to keep the solar thermal collectors if possible, and I do want a battery.", battery))
                .isEqualTo("…and I do want a battery.");
        assertThat(UpsellEngine.excerpt("We want a battery storage system eventually, and maybe a wallbox for the new car too.", battery))
                .isEqualTo("We want a battery storage system eventually…");
        assertThat(UpsellEngine.excerpt("I do want a battery.", battery)).isEqualTo("I do want a battery.");
    }

    @Test
    void customerWishBeatsInferenceAndDeclinedOffersStayOut() {
        var withWish = ids(evaluate("pv", Map.of(WISHES, text("Battery storage wanted; maybe a wallbox in a few years.", 23))));
        assertThat(withWish).containsExactly("battery", "wallbox", "paperwork");

        var declined = evaluate("pv", Map.of(WISHES, text("11 kW wallbox for the new electric car; no battery for now.", 13),
                HEMS, radio(HEMS, "No")));
        assertThat(ids(declined)).containsExactly("wallbox", "dynamic_tariff", "paperwork");
        Suggestion wallbox = declined.getFirst();
        assertThat(wallbox.strength()).isEqualTo(3);
        assertThat(wallbox.evidence()).containsExactly(Evidence.transcript(13, "11 kW wallbox for the new electric car; no battery for now."));
    }

    @Test
    void oldPvGetsTheU20PackageAndNoBatteryWhenOneIsInstalled() {
        var items = Map.of(
                EXISTING_PV, radio(EXISTING_PV, "Yes"),
                EXISTING_PV_DETAILS, text("4.2 kWp PV system from 2004 with an existing battery added in 2019.", 40));
        var suggestions = evaluate("pv", items);
        assertThat(ids(suggestions)).contains("pv_u20").doesNotContain("battery");
        assertThat(suggestions.stream().filter(s -> s.offer().id().equals("pv_u20")).findFirst().orElseThrow().evidence())
                .containsExactly(Evidence.transcript(40, "4.2 kWp PV system from 2004 with an existing battery added in 2019."));

        var recent = evaluate("pv", Map.of(EXISTING_PV, radio(EXISTING_PV, "Yes"),
                EXISTING_PV_DETAILS, text("5.4 kWp, installed 2012", 13)));
        assertThat(ids(recent)).doesNotContain("pv_u20").contains("battery");
    }

    @Test
    void heatPumpOnlyForPvVisitsWithOldHeatingAndNoDistrictHeating() {
        var old = evaluate("pv", Map.of(BUILDING, text("House from 1971 with an extension from 1979 heated with night-storage heaters.", 43)));
        assertThat(ids(old).getFirst()).isEqualTo("heat_pump");
        // The house year does not make the 2015 boiler old.
        var recentBoiler = evaluate("pv", Map.of(BUILDING, text("House built in 1974; gas boiler replaced in 2015.", 16)));
        assertThat(ids(recentBoiler)).doesNotContain("heat_pump");
        var district = evaluate("pv", Map.of(BUILDING, text("Oil boiler from 1994.", 5),
                WISHES, text("We're on district heating for the hot water.", 9)));
        assertThat(ids(district)).doesNotContain("heat_pump");
        var both = evaluate("both", Map.of(BUILDING, text("Oil boiler from 1994.", 5)));
        assertThat(ids(both)).doesNotContain("heat_pump");
    }

    @Test
    void photoFindingsAndCabinetAnswerSuggestTheMeterCabinet() {
        var photo = engine.evaluate(new VisitInput("pv", 2026, checklist, fill(Map.of()),
                List.of(new PhotoFinding("IMG_3192.jpg", "Close-up of old porcelain screw-in fuses"))));
        Suggestion cabinet = photo.stream().filter(s -> s.offer().id().equals("meter_cabinet")).findFirst().orElseThrow();
        assertThat(cabinet.evidence()).containsExactly(Evidence.photo("IMG_3192.jpg"));
        assertThat(cabinet.reason().en()).isEqualTo("Old screw-in fuses");

        var answered = evaluate("pv", Map.of(CABINET, new FilledItem("Yes", FillStatus.CONFLICT, null,
                List.of(Evidence.photo("IMG_3191.jpg")), null)));
        assertThat(answered.stream().filter(s -> s.offer().id().equals("meter_cabinet")).findFirst().orElseThrow().strength()).isEqualTo(3);
    }

    @Test
    void evidenceIsRequiredExceptForTheServiceItem() {
        // A heat pump visit with no answers yet: nothing to cite, so only the always-available paperwork service.
        assertThat(ids(evaluate("hp", Map.of()))).containsExactly("paperwork");
        assertThat(ids(evaluate(null, Map.of()))).isEmpty();
    }

    @Test
    void summaryAddsInterestedOneOffRangesAndListsMonthlyItems() {
        var battery = offer("battery", new Range(5000, 9000), null, "yes", false);
        var hems = offer("hems", new Range(500, 1500), new Range(3, 8), "yes", false);
        var wallbox = offer("wallbox", new Range(1500, 2500), null, "no", false);
        var dismissed = offer("heat_pump", new Range(25000, 40000), null, "yes", true);
        var summary = UpsellService.summary(List.of(battery, hems, wallbox, dismissed));
        assertThat(summary.interestedCount()).isEqualTo(2);
        assertThat(summary.oneOff()).isEqualTo(new Range(5500, 10500));
        assertThat(summary.monthly()).extracting(UpsellResponse.MonthlyLine::id).containsExactly("hems");
        assertThat(summary.text().de()).contains("· Batteriespeicher: 5.000–9.000 €", "Einmalig zusammen: ca. 5.500–10.500 €",
                "500–1.500 € + 3–8 € pro Monat", "finalen Preis bekommst du nach der Planung");
        assertThat(UpsellService.summary(List.of(wallbox)).text()).isNull();
    }

    private static UpsellResponse.Offer offer(String id, Range oneOff, Range monthly, String interested, boolean dismissed) {
        Map<String, String> names = Map.of("battery", "Batteriespeicher", "hems", "Energiemanagement", "wallbox", "Wallbox", "heat_pump", "Wärmepumpe");
        return new UpsellResponse.Offer(id, new Localized(id, names.get(id)), null, null, List.of(), 3, false, true,
                oneOff, monthly, null, true, interested, dismissed);
    }

    private static List<Suggestion> evaluate(String scope, Map<String, FilledItem> items) {
        return engine.evaluate(new VisitInput(scope, 2026, checklist, fill(items), List.of()));
    }

    private static List<String> ids(List<Suggestion> suggestions) {
        return suggestions.stream().map(s -> s.offer().id()).toList();
    }

    private static FilledChecklist fill(Map<String, FilledItem> items) {
        return new FilledChecklist(new LinkedHashMap<>(items), List.of());
    }

    private static FilledItem text(String value, int segment) {
        return new FilledItem(value, FillStatus.FILLED, null, List.of(Evidence.transcript(segment, value)), null);
    }

    private static FilledItem radio(String itemId, String label) {
        ChecklistItem item = new ChecklistEngine().indexById(checklist).get(itemId).item();
        String part = item.safeParts().stream().filter(p -> label.equals(p.displayLabel())).findFirst().orElseThrow().id();
        return new FilledItem(part, FillStatus.FILLED, null, List.of(Evidence.transcript(1, label)), null);
    }
}
