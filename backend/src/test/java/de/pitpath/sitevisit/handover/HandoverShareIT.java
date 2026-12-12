package de.pitpath.sitevisit.handover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.handover.HandoverModels.FundingTotal;
import de.pitpath.sitevisit.handover.HandoverSources.FundingTotalSource;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HandoverShareIT {

    private static final String API = "/api/v1";
    @TempDir static Path storageDir;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.content-storage.local-dir", storageDir::toString);
    }

    /** Stands in for the funding feature: the handover shows its total and nothing else. */
    @TestConfiguration
    static class Funding {
        @Bean
        @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
        FundingTotalSource fundingTotal() {
            return visitId -> Optional.of(new FundingTotal(9876, null));
        }
    }

    private JsonNode body(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    @Test
    void sharesRevocableReadOnlyLinksWithHtmlPdfAndPhotos() throws Exception {
        JsonNode visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"PV - Größe","customerName":"Jörg Weiß","visitDate":"2026-12-11","address":"Hauptstraße 1, 12345 Köln",
                 "details":{"scope":"pv","start":"09:00","end":"10:00","speakers":{"Speaker 1":"Consultant Lea Brandt"}}}
                """)).andExpect(status().isCreated()));
        String visitPath = API + "/visits/" + visit.path("id").asText();
        byte[] photo = HandoverHtmlTest.jpeg(1200, 900);
        JsonNode uploaded = body(mvc.perform(multipart(visitPath + "/photos")
                .file(new MockMultipartFile("file", "roof.jpg", "image/jpeg", photo))).andExpect(status().isCreated()));

        // No link until the consultant asks for one.
        JsonNode before = body(mvc.perform(get(visitPath + "/handover")).andExpect(status().isOk()));
        assertThat(before.path("share").isNull()).isTrue();
        assertThat(before.path("handover").path("header").path("customerName").asText()).isEqualTo("Jörg Weiß");

        JsonNode shared = body(mvc.perform(post(visitPath + "/handover/share")).andExpect(status().isOk()));
        String token = shared.path("share").path("token").asText();
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(shared.path("share").path("url").asText()).endsWith("/handover/" + token);
        assertThat(shared.path("texts").path("whatsappUrl").asText()).startsWith("https://wa.me/?text=");
        assertThat(shared.path("texts").path("mailto").asText()).startsWith("mailto:?subject=");
        // Asking again returns the same link.
        JsonNode again = body(mvc.perform(post(visitPath + "/handover/share")).andExpect(status().isOk()));
        assertThat(again.path("share").path("token").asText()).isEqualTo(token);

        String html = mvc.perform(get("/handover/" + token)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow"))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Jörg Weiß").contains("Hauptstraße 1").contains("Expected funding total")
                .contains("9.876 €").contains("/handover/" + token + ".pdf");

        byte[] pdf = mvc.perform(get("/handover/" + token + ".pdf")).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("handover-jorg-wei.pdf")))
                .andReturn().getResponse().getContentAsByteArray();
        try (var doc = Loader.loadPDF(pdf)) {
            assertThat(new PDFTextStripper().getText(doc)).contains("Jörg Weiß", "Hauptstraße 1, 12345 Köln", "9.876 €");
        }

        mvc.perform(get("/handover/" + token + ".pdf").param("download", "true")).andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")));

        String photoId = uploaded.path("id").asText();
        mvc.perform(get("/handover/" + token + "/photos/" + photoId)).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG));
        mvc.perform(get("/handover/" + token + "/photos/" + UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(get("/handover/assets/Geist.ttf")).andExpect(status().isOk());
        mvc.perform(get("/handover/assets/..%2Fapplication.yml")).andExpect(status().isNotFound());

        // Unknown links are 404, too-short tokens are never looked up.
        mvc.perform(get("/handover/" + "A".repeat(43))).andExpect(status().isNotFound());
        mvc.perform(get("/handover/short")).andExpect(status().isNotFound());

        // Rotating revokes the old link at once.
        JsonNode rotated = body(mvc.perform(post(visitPath + "/handover/share").param("rotate", "true")).andExpect(status().isOk()));
        String next = rotated.path("share").path("token").asText();
        assertThat(next).isNotEqualTo(token);
        mvc.perform(get("/handover/" + token)).andExpect(status().isGone());
        mvc.perform(get("/handover/" + token + ".pdf")).andExpect(status().isGone());
        mvc.perform(get("/handover/" + token + "/photos/" + photoId)).andExpect(status().isGone());
        mvc.perform(get("/handover/" + next)).andExpect(status().isOk());

        // Revoking stops the current link too.
        mvc.perform(delete(visitPath + "/handover/share")).andExpect(status().isOk())
                .andExpect(jsonPath("$.share").doesNotExist());
        mvc.perform(get("/handover/" + next)).andExpect(status().isGone());
        JsonNode after = body(mvc.perform(get(visitPath + "/handover")).andExpect(status().isOk()));
        assertThat(after.path("share").isNull()).isTrue();

        // Deleting the visit removes its links.
        mvc.perform(delete(visitPath)).andExpect(status().isNoContent());
        mvc.perform(get("/handover/" + next)).andExpect(status().isNotFound());
    }

    @Test
    void unknownVisitHasNoHandover() throws Exception {
        mvc.perform(get(API + "/visits/" + UUID.randomUUID() + "/handover")).andExpect(status().isNotFound());
        mvc.perform(post(API + "/visits/" + UUID.randomUUID() + "/handover/share")).andExpect(status().isNotFound());
    }
}
