package de.pitpath.sitevisit.upsell;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.repositories.VisitRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import de.pitpath.sitevisit.pipeline.spi.SpeechTranscriber;
import de.pitpath.sitevisit.pipeline.spi.TextClaimExtractor;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.pipeline.text-strategy=fixture",
        "app.pipeline.synthesis-strategy=fixture",
        "app.pipeline.stt-strategy=fixture",
        "app.pipeline.enable-second-pass-ocr=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UpsellApiIT {

    private static final String API = "/api/v1/visits";
    @TempDir static Path storageDir;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired VisitRepository visits;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.content-storage.local-dir", storageDir::toString);
    }

    @Test
    void suggestsOffersFromTheChecklistAndKeepsConsultantDecisions() throws Exception {
        JsonNode visit = body(mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Upsell visit","visitDate":"2026-10-14","details":{"scope":"pv"}}
                """)).andExpect(status().isCreated()));
        UUID id = UUID.fromString(visit.path("id").asText());
        String path = API + "/" + id + "/upsells";

        JsonNode empty = body(mvc.perform(get(path)).andExpect(status().isOk()));
        assertThat(ids(empty)).containsExactly("paperwork");
        assertThat(empty.path("placeholder").asBoolean()).isTrue();
        assertThat(empty.path("priceNote").path("en").asText()).isEqualTo("Rough guide price, final price after planning");

        // Simulate a finished pipeline run with the reference answers of case 07 (old cabinet, new electric car).
        var entity = visits.findById(id).orElseThrow();
        entity.setFilledChecklistJson(Files.readString(Path.of("../test-suite/cases/case-07/expected.json")));
        visits.saveAndFlush(entity);

        JsonNode offers = body(mvc.perform(get(path)).andExpect(status().isOk()));
        assertThat(ids(offers)).containsExactly("meter_cabinet", "wallbox", "dynamic_tariff", "paperwork");
        JsonNode cabinet = offers.path("offers").get(0);
        assertThat(cabinet.path("reason").path("en").asText()).isEqualTo("Meter cabinet needs replacing");
        // The photo, not the homeowner's contradicted claim, comes first.
        assertThat(cabinet.path("evidence").get(0).path("file").asText()).isEqualTo("IMG_3191.jpg");
        assertThat(offers.path("offers").get(3).path("evidence")).isEmpty();
        assertThat(cabinet.path("oneOff").path("low").asInt()).isEqualTo(1500);
        assertThat(offers.path("offers").get(2).path("monthly").path("high").asInt()).isEqualTo(10);
        assertThat(offers.path("summary").path("interestedCount").asInt()).isZero();
        assertThat(offers.path("summary").path("text").isNull()).isTrue();

        patch(path, """
                {"offerId":"meter_cabinet","mentioned":true,"interested":"yes"}
                """).andExpect(status().isOk());
        patch(path, """
                {"offerId":"wallbox","mentioned":true,"interested":"yes"}
                """).andExpect(status().isOk());
        patch(path, """
                {"offerId":"dynamic_tariff","interested":"yes"}
                """).andExpect(status().isOk());
        // The customer asks about a battery although the checklist declined it: it stays listed as added.
        patch(path, """
                {"offerId":"battery","interested":"no"}
                """).andExpect(status().isOk());
        JsonNode decided = body(patch(path, """
                {"offerId":"paperwork","dismissed":true}
                """).andExpect(status().isOk()));

        assertThat(ids(decided)).containsExactly("meter_cabinet", "wallbox", "dynamic_tariff", "paperwork", "battery");
        JsonNode battery = decided.path("offers").get(4);
        assertThat(battery.path("suggested").asBoolean()).isFalse();
        assertThat(battery.path("interested").asText()).isEqualTo("no");
        assertThat(decided.path("offers").get(3).path("dismissed").asBoolean()).isTrue();
        JsonNode summary = decided.path("summary");
        assertThat(summary.path("interestedCount").asInt()).isEqualTo(3);
        assertThat(summary.path("oneOff").path("low").asInt()).isEqualTo(3000);
        assertThat(summary.path("oneOff").path("high").asInt()).isEqualTo(5500);
        assertThat(summary.path("monthly").get(0).path("id").asText()).isEqualTo("dynamic_tariff");
        assertThat(summary.path("text").path("de").asText()).contains("Einmalig zusammen: ca. 3.000–5.500 €", "vorläufig");

        JsonNode unset = body(patch(path, """
                {"offerId":"wallbox","interested":"unset"}
                """).andExpect(status().isOk()));
        assertThat(unset.path("offers").get(1).path("interested").isMissingNode()).isTrue();
        assertThat(unset.path("offers").get(1).path("mentioned").asBoolean()).isTrue();

        patch(path, """
                {"offerId":"alarm_system","interested":"yes"}
                """).andExpect(status().isBadRequest());
        patch(path, """
                {"offerId":"wallbox","interested":"maybe"}
                """).andExpect(status().isBadRequest());
        mvc.perform(get(API + "/" + UUID.randomUUID() + "/upsells")).andExpect(status().isNotFound());

        mvc.perform(delete(API + "/" + id)).andExpect(status().isNoContent());
    }

    private ResultActions patch(String path, String content) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path)
                .contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static java.util.List<String> ids(JsonNode response) {
        return response.path("offers").valueStream().map(offer -> offer.path("id").asText()).toList();
    }

    /** No pipeline runs here; the fixture strategies only satisfy the orchestrator's strategy selection. */
    @TestConfiguration
    static class Strategies {
        @Bean
        TextClaimExtractor fixtureText() {
            TextClaimExtractor stub = mock(TextClaimExtractor.class);
            when(stub.strategyName()).thenReturn("fixture");
            return stub;
        }

        @Bean
        ChecklistSynthesizer fixtureSynthesis() {
            ChecklistSynthesizer stub = mock(ChecklistSynthesizer.class);
            when(stub.strategyName()).thenReturn("fixture");
            return stub;
        }

        @Bean
        SpeechTranscriber fixtureTranscriber() {
            SpeechTranscriber stub = mock(SpeechTranscriber.class);
            when(stub.strategyName()).thenReturn("fixture");
            return stub;
        }
    }
}
