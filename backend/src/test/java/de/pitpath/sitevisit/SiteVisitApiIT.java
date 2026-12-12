package de.pitpath.sitevisit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static de.pitpath.sitevisit.checklist.ChecklistEngineTest.conditionalChecklist;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "app.pipeline.text-strategy=fixture",
        "app.pipeline.synthesis-strategy=fixture",
        "app.pipeline.stt-strategy=fixture",
        "app.pipeline.enable-second-pass-ocr=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SiteVisitApiIT {

    private static final String API = "/api/v1";
    private static final String PROPERTY = "95a7efc3-2acd-4307-a42a-d973f618f6bc";
    @TempDir static Path storageDir;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired StageStubs stages;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.content-storage.local-dir", storageDir::toString);
    }

    @Test
    void runsTheVisitLifecycleAndPreservesConcurrentOperatorEdits() throws Exception {
        JsonNode templates = body(mvc.perform(get(API + "/checklists")).andExpect(status().isOk()).andReturn());
        List<JsonNode> defaults = templates.valueStream().filter(template -> template.path("isDefault").asBoolean()).toList();
        assertThat(defaults).hasSize(1);
        JsonNode defaultTemplate = defaults.getFirst();
        String newVisit = """
                {"title":"First appointment","customerName":"Customer","visitDate":"2026-12-11","address":"Main Street 1"}
                """;
        JsonNode visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON).content(newVisit))
                .andExpect(status().isCreated()).andReturn());
        assertThat(visit.path("checklistTemplateId").asText()).isEqualTo(defaultTemplate.path("id").asText());
        String path = API + "/visits/" + visit.path("id").asText();
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Electrical survey","customerName":"Customer","visitDate":"2026-12-11"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.title").value("Electrical survey"));

        byte[] image = image();
        JsonNode uploaded = body(mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file",
                "cabinet.png", "image/png", image))).andExpect(status().isCreated()).andReturn());
        assertThat(uploaded.path("quality").path("likelyBlurry").asBoolean()).isTrue();
        String photoId = uploaded.path("id").asText();
        String photoPath = uploaded.path("originalUrl").asText();
        String etag = "\"" + uploaded.path("sha256").asText() + "\"";
        mvc.perform(get(photoPath)).andExpect(status().isOk()).andExpect(content().bytes(image))
                .andExpect(header().string("ETag", etag));
        mvc.perform(get(photoPath).header("If-None-Match", etag)).andExpect(status().isNotModified());
        mvc.perform(get(photoPath).param("variant", "thumb")).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG)).andExpect(header().string("ETag", etag));

        mvc.perform(put(path + "/transcript").contentType(MediaType.APPLICATION_JSON).content("""
                {"meetingName":"Visit","segments":[{"timeSeconds":2,"speaker":"Customer","text":"It is a detached house."}]}
                """)).andExpect(status().isOk());
        mvc.perform(put(path + "/transcript").contentType(MediaType.APPLICATION_JSON).content("""
                {"meetingName":"Visit","segments":[{"timeSeconds":5,"speaker":"Customer","text":"It's a single-family house."}]}
                """)).andExpect(status().isOk());
        mvc.perform(post(path + "/transcript").contentType(MediaType.APPLICATION_JSON).content("""
                {"segments":[{"timeSeconds":7,"speaker":"Installer","text":"Thank you."}]}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.transcript.segments[0].timeSeconds").value(5))
                .andExpect(jsonPath("$.transcript.segments[1].timeSeconds").value(7));
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "email.txt", "text/plain",
                        "The meter is in the basement.".getBytes())).param("photoId", photoId))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.photoFilename").value("cabinet.png"));
        mvc.perform(get(path + "/runs")).andExpect(jsonPath("$").isEmpty());
        mvc.perform(multipart(path + "/audio").file(new MockMultipartFile("file", "memo.wav", "audio/wav", new byte[]{1, 2}))
                        .param("contextPhotoId", photoId).param("updateChecklist", "true"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.photoFilename").doesNotExist()).andExpect(jsonPath("$.text").doesNotExist());

        JsonNode automatic = body(mvc.perform(get(path + "/runs")).andExpect(status().isOk()).andReturn());
        assertThat(automatic.size()).isOne();
        assertThat(automatic.get(0).path("incremental").asBoolean()).isTrue();
        String firstRun = path + "/runs/" + automatic.get(0).path("id").asText();
        JsonNode first = waitForRun(firstRun);
        assertThat(first.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(first.path("verification").path("valid").asBoolean()).isTrue();
        JsonNode baseline = body(mvc.perform(get(path + "/checklist/export")).andExpect(status().isOk()).andReturn());
        assertThat(baseline.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("items", "flags");
        assertThat(baseline.path("items").path(PROPERTY).path("evidence").get(0).path("quote").asText())
                .isEqualTo("It's a single-family house.");
        var stream = mvc.perform(get(firstRun + "/events").accept(MediaType.TEXT_EVENT_STREAM_VALUE))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(stream)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"status\":\"completed\"")));
        JsonNode sourceList = body(mvc.perform(get(path + "/sources")).andExpect(status().isOk()).andReturn());
        assertThat(sourceList.size()).isEqualTo(3);
        assertThat(sourceList.get(2).path("text").asText()).isEqualTo("In this photo the meter is on the left.");
        assertThat(sourceList.get(2).path("photoFilename").asText()).isEqualTo("cabinet.png");
        assertThat(stages.transcriptions.get()).isEqualTo(1);
        JsonNode listed = body(mvc.perform(get(path + "/photos")).andExpect(status().isOk()).andReturn());
        assertThat(listed.get(0).path("observation").path("summary").asText()).isEqualTo("Visit photo");
        String initialAnalyzedAt = listed.get(0).path("analyzedAt").asText();
        assertThat(listed.get(0).path("seriesCheck").path("issues").get(0).asText()).isEqualTo("glare");
        String photoCheck = "148134d0-069e-402e-8098-3799af32c279";
        String exposure = "35835be6-be60-4433-9ec5-3ddcecf98151";
        mvc.perform(patch(path + "/items/" + photoCheck).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("value", List.of(exposure), "status", "filled"))))
                .andExpect(status().isOk());

        mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", "new.png", "image/png", image)))
                .andExpect(status().isCreated());
        stages.pauseNewPhoto = true;
        String nextRun = queue(path, true);
        String latest;
        try {
            assertThat(stages.newPhotoStarted.await(5, TimeUnit.SECONDS)).isTrue();
            // The text read can finish before the paused photo. Publication still needs both.
            assertThat(stages.textWhilePaused.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(stages.synthesized.get()).isEqualTo(1);
            mvc.perform(post(path + "/runs").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isConflict()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
            for (String name : List.of("roof.png", "wall.png")) {
                mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", name, "image/png", image))
                        .param("updateChecklist", "true")).andExpect(status().isCreated());
            }
            JsonNode pending = body(mvc.perform(get(path + "/runs")).andExpect(status().isOk()).andReturn());
            assertThat(pending.size()).isEqualTo(3);
            assertThat(pending.get(0).path("status").asText()).isEqualTo("QUEUED");
            latest = path + "/runs/" + pending.get(0).path("id").asText();
            mvc.perform(patch(path + "/items/" + PROPERTY).contentType(MediaType.APPLICATION_JSON).content("""
                    {"value":"Semi-detached house","status":"filled","note":"Confirmed on site"}
                    """)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.lockedOverrides['" + PROPERTY + "'].locked").value(true))
                    .andExpect(jsonPath("$.lockedOverrides['" + photoCheck + "'].locked").value(true))
                    .andExpect(jsonPath("$.completion.filledItems").value(2));
        } finally {
            stages.resume.countDown();
        }
        assertThat(waitForRun(nextRun).path("status").asText()).isEqualTo("SUPERSEDED");
        assertThat(waitForRun(latest).path("status").asText()).isEqualTo("COMPLETED");
        mvc.perform(get(path + "/checklist/export")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items['" + PROPERTY + "'].value").value("Semi-detached house"));
        mvc.perform(get(path + "/photos")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].analyzedAt").value(initialAnalyzedAt))
                .andExpect(jsonPath("$[1].observation.filename").value("new.png"))
                .andExpect(jsonPath("$[3].observation.filename").value("wall.png"));
        mvc.perform(get(path + "/checklist/export")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items['" + photoCheck + "'].value[0]").value(exposure));
        mvc.perform(delete(path + "/items/" + photoCheck)).andExpect(status().isOk());
        assertThat(stages.analyzed.get()).isEqualTo(4);
        assertThat(stages.synthesized.get()).isEqualTo(2);
        assertThat(stages.transcriptions.get()).isEqualTo(1);

        mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                .content("{\"recipient\":\"customer@example.com\",\"language\":\"en\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.subject").value("Visit follow-up"));
        // A second edit must not replace the original, cited pipeline answer.
        String field = path + "/items/" + PROPERTY;
        mvc.perform(patch(field).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"missing\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lockedOverrides['" + PROPERTY + "'].original.evidence[0].quote")
                        .value("It's a single-family house."));
        mvc.perform(delete(field)).andExpect(status().isOk())
                .andExpect(jsonPath("$.lockedOverrides").isEmpty());
        assertThat(body(mvc.perform(get(path + "/checklist/export")).andReturn()).path("items").path(PROPERTY))
                .isEqualTo(baseline.path("items").path(PROPERTY));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isNotFound());
        try (var files = java.nio.file.Files.walk(storageDir)) {
            assertThat(files.filter(java.nio.file.Files::isRegularFile).toList()).isEmpty();
        }
    }

    @Test
    void attendance17IsExplicitReversibleAndDoesNotDeleteAnything() throws Exception {
        var original = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Attendance 17","visitDate":"2021-01-03","notes":"Keep me"}
                """)).andExpect(status().isCreated()).andExpect(jsonPath("$.attendance").value("PLANNED")).andReturn());
        String path = API + "/visits/" + original.path("id").asText();
        String previous = "PLANNED";
        for (String next : List.of("ATTENDED", "MISSED", "CANCELLED", "PLANNED")) {
            for (int i = 0; i < 2; i++) {
                mvc.perform(put(path + "/attendance").contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("previous", previous, "attendance", next))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.attendance").value(next))
                        .andExpect(jsonPath("$.notes").value("Keep me"));
            }
            previous = next;
        }
        mvc.perform(put(path + "/attendance").contentType(MediaType.APPLICATION_JSON).content("""
                {"previous":"ATTENDED","attendance":"CANCELLED"}
                """)).andExpect(status().isConflict());
        mvc.perform(get(path)).andExpect(jsonPath("$.attendance").value("PLANNED"));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void address04RoundTripsComponentsAndLetsOlderClientsChangeLocation() throws Exception {
        var created = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Address 04","visitDate":"2027-01-03","details":{"scope":"pv",
                 "siteAddress":{"street":" Am Park ","number":"12 b","postcode":"01067","city":"Dresden","country":"DE"}}}
                """)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.address").value("Am Park 12 b, 01067 Dresden, DE")).andReturn());
        String path = API + "/visits/" + created.path("id").asText();
        mvc.perform(get(path)).andExpect(jsonPath("$.details.siteAddress.postcode").value("01067"))
                .andExpect(jsonPath("$.details.siteAddress.number").value("12 b"));
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Address 04","address":"Am Park 12 b, 01067 Dresden, DE","details":{"scope":"pv","start":"09:00"}}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.details.siteAddress.city").value("Dresden"));
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Address 04","address":"Example Street 5"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.address").value("Example Street 5"))
                .andExpect(jsonPath("$.details.siteAddress").doesNotExist())
                .andExpect(jsonPath("$.details.start").value("09:00"));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void onlyPhotoChecksAreAcceptedAndTheyClearWithTheAnswer(
            @Autowired de.pitpath.sitevisit.repositories.VisitRepository visits) throws Exception {
        String path = newPhotoVisit();
        attachPhoto(path, "cabinet.png", "Cabinet.png", image());
        String field = path + "/items/" + PROPERTY;
        String note = field + "/reminder";
        var before = body(mvc.perform(get(path + "/checklist/export")).andReturn());
        for (String retired : java.util.List.of("ASK_CUSTOMER", "NO_ACCESS")) {
            mvc.perform(put(note).contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"reason":"%s"}
                            """.formatted(retired))).andExpect(status().isBadRequest());
        }
        var stored = visits.require(java.util.UUID.fromString(path.substring(path.lastIndexOf('/') + 1)));
        stored.setFieldReminders(Map.of(PROPERTY, new de.pitpath.sitevisit.requests.ItemReminder("NO_ACCESS", null)));
        visits.saveAndFlush(stored);
        mvc.perform(get(path + "/checklist")).andExpect(status().isOk())
                .andExpect(jsonPath("$.fieldReminders").isEmpty());
        mvc.perform(put(note).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"reason":"CHECK_PHOTO","photo":"outside.jpg"}
                        """)).andExpect(status().isBadRequest());
        String check = """
                {"reason":"CHECK_PHOTO","photo":"cabinet.png"}
                """;
        mvc.perform(put(note).contentType(MediaType.APPLICATION_JSON).content(check))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lockedOverrides").isEmpty())
                .andExpect(jsonPath("$.fieldReminders['" + PROPERTY + "'].photo").value("cabinet.png"));
        assertThat(body(mvc.perform(get(path + "/checklist/export")).andReturn())).isEqualTo(before);
        mvc.perform(delete(note)).andExpect(status().isOk()).andExpect(jsonPath("$.fieldReminders").isEmpty());
        mvc.perform(put(note).contentType(MediaType.APPLICATION_JSON).content(check)).andExpect(status().isOk());
        mvc.perform(patch(field).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"status":"filled","value":"Single-family house"}
                        """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fieldReminders").isEmpty());
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void whatsappDraftUsesOnlySelectedOpenQuestionsAndNeverRepeatsAnAnsweredRequest() throws Exception {
        var visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"title":"Solar visit","customerName":"Robin Weber","details":{"scope":"pv"}}
                        """)).andExpect(status().isCreated()).andReturn());
        String path = API + "/visits/" + visit.get("id").asText();
        JsonNode checklist = body(mvc.perform(get(path + "/checklist")).andReturn());
        JsonNode options = checklist.get("followUpQuestions");
        JsonNode checks = checklist.get("followUpSiteChecks");
        assertThat(options.get(0).path("label").asText()).isEqualTo("Date of birth");
        assertThat(options.toString()).doesNotContain("Hot water supply", "Geburtsdatum", "Scaffolding");
        assertThat(checks.toString()).contains("Scaffolding feasibility", "Meter cabinet interior")
                .doesNotContain("Date of birth", "Indoor unit", "Wall penetration", "heat pump");
        String birthday = options.get(0).get("id").asText();
        String request = json.writeValueAsString(Map.of("language","de","channel","whatsapp","itemIds",List.of(birthday)));
        mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                .content(request.replace(birthday, checks.get(0).get("id").asText()))).andExpect(status().isConflict());
        var combined = body(mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("channel", "whatsapp", "language", "de",
                        "itemIds", List.of(birthday), "requestVisitTime", true))))
                .andExpect(status().isOk()).andReturn());
        assertThat(combined.path("message").asText()).contains("Geburtsdatum", "Vor-Ort-Termin")
                .doesNotContain("Scaffolding", "Meter cabinet");
        mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"channel":"whatsapp","language":"en","requestVisitTime":true}
                        """)).andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("specialist")));
        JsonNode german = body(mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                .content(request)).andExpect(status().isOk()).andReturn());
        assertThat(german.get("subject").asText()).isEmpty();
        assertThat(german.get("message").asText()).contains("Hallo Robin!", "Geburtsdatum")
                .doesNotContain("Zähler", "Weber", "[missing]", "Vor-Ort-Termin");
        mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                        .content(request.replace("\"de\"", "\"en\""))).andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("date of birth")));
        mvc.perform(patch(path + "/items/" + birthday).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"value":"01.01.1980","status":"filled"}
                        """)).andExpect(status().isOk());
        mvc.perform(post(path + "/follow-up").contentType(MediaType.APPLICATION_JSON)
                .content(request)).andExpect(status().isConflict());
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void acceptsSearchablePdfsAndRejectsUnreadableOrUnrelatedEvidence() throws Exception {
        var visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Documents\"}")).andExpect(status().isCreated()).andReturn());
        String path = API + "/visits/" + visit.path("id").asText();
        var out = new ByteArrayOutputStream();
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            pdf.addPage(page);
            try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf, page)) {
                stream.beginText();
                stream.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                stream.showText("Cabinet in cellar");
                stream.endText();
            }
            pdf.save(out);
        }
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "survey.pdf",
                "application/pdf", out.toByteArray()))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString("Cabinet in cellar")));
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "broken.pdf",
                "application/pdf", new byte[]{1,2}))).andExpect(status().isBadRequest());
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "note.txt",
                "text/plain", "Note".getBytes())).param("photoId", java.util.UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());
        for (String file : List.of("first.png", "copy.png")) {
            mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", file,
                    "image/png", image()))).andExpect(status().isCreated());
        }
        var files = body(mvc.perform(get(path + "/photos")).andReturn());
        String context = files.get(0).get("id").asText();
        mvc.perform(multipart(path + "/audio").file(new MockMultipartFile("file", "general.wav", "audio/wav", new byte[]{1}))
                        .param("contextPhotoId",context).param("transcript","The visit is over."))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.photoFilename").doesNotExist());
        mvc.perform(multipart(path + "/audio").file(new MockMultipartFile("file", "spoken.wav", "audio/wav", new byte[]{2}))
                        .param("contextPhotoId",context).param("transcript","Auf diesem Foto sieht man den Zähler."))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.photoFilename").value("copy.png"));
        mvc.perform(get(path + "/photos")).andExpect(jsonPath("$[0].quality.exactDuplicate").value(true))
                .andExpect(jsonPath("$[0].quality.likelyDuplicateOf").value("first.png"));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void customTemplatesStayWithTheScheduleAndTheOriginalRemainsAvailable() throws Exception {
        String day = "/days/" + java.util.UUID.randomUUID();
        String other = "/days/" + java.util.UUID.randomUUID();
        String collection = API + "/checklists";
        JsonNode before = body(mvc.perform(get(collection + day)).andExpect(status().isOk()).andReturn());
        assertThat(before.size()).isOne();
        assertThat(before.get(0).path("isDefault").asBoolean()).isTrue();
        String original = before.get(0).path("id").asText();
        JsonNode item = body(mvc.perform(post(collection + day).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("name", "Meter survey", "checklist", conditionalChecklist()))))
                .andExpect(status().isCreated()).andReturn()).path("summary");
        String id = item.path("id").asText();
        assertThat(item.path("isDefault").asBoolean()).isFalse();
        String create = json.writeValueAsString(Map.of("title", "Site visit", "checklistTemplateId", id));
        for (String elsewhere : List.of("", other)) {
            JsonNode choices = body(mvc.perform(get(collection + elsewhere)).andExpect(status().isOk()).andReturn());
            assertThat(choices.valueStream().map(n -> n.path("id").asText())).contains(original).doesNotContain(id);
            mvc.perform(get(collection + elsewhere + "/" + id)).andExpect(status().isNotFound());
            mvc.perform(post(API + "/visits" + elsewhere).contentType(MediaType.APPLICATION_JSON)
                    .content(create)).andExpect(status().isNotFound());
        }
        mvc.perform(get(collection + day + "/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.name").value("Meter survey"));
        mvc.perform(get(collection + day + "/" + original)).andExpect(status().isOk());
        String calendar = API + "/visits" + day;
        String visitId = body(mvc.perform(post(calendar).contentType(MediaType.APPLICATION_JSON)
                .content(create)).andExpect(status().isCreated()).andReturn()).path("id").asText();
        mvc.perform(get(API + "/visits/" + visitId + "/checklist")).andExpect(status().isOk())
                .andExpect(jsonPath("$.completion.totalRequiredTasks").value(1));
        assertThat(body(mvc.perform(get(collection + day)).andReturn()).size()).isEqualTo(2);
        mvc.perform(delete(API + "/visits/" + visitId)).andExpect(status().isNoContent());
    }

    @Test
    void validatesTemplatesAndUpdatesVisibleTasksAfterAnOverride() throws Exception {
        mvc.perform(post(API + "/checklists").contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"Invalid","checklist":{"type":"h360Request","blocks":[null]}}
                """)).andExpect(status().isBadRequest());
        JsonNode template = body(mvc.perform(post(API + "/checklists").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("checklist", conditionalChecklist()))))
                .andExpect(status().isCreated()).andReturn());
        JsonNode visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("title", "Meter survey",
                        "checklistTemplateId", template.path("summary").path("id").asText()))))
                .andExpect(status().isCreated()).andReturn());
        String path = API + "/visits/" + visit.path("id").asText();
        mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", "meter.png", "image/png", image())))
                .andExpect(status().isCreated());
        mvc.perform(patch(path + "/items/slot").contentType(MediaType.APPLICATION_JSON).content("""
                {"value":{"close":["meter.png"]},"status":"filled"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.items.slot").doesNotExist());
        mvc.perform(patch(path + "/items/gate").contentType(MediaType.APPLICATION_JSON).content("""
                {"value":"yes","status":"filled"}
                """)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.slot.value.close[0]").value("meter.png"))
                .andExpect(jsonPath("$.completion.totalRequiredTasks").value(3))
                .andExpect(jsonPath("$.completion.doneRequiredTasks").value(2));
        mvc.perform(patch(path + "/items/gate").contentType(MediaType.APPLICATION_JSON).content("""
                {"value":"no","status":"filled"}
                """)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.slot").doesNotExist())
                .andExpect(jsonPath("$.completion.totalRequiredTasks").value(1));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void importsOnlyVisitInputsFromTheCaseDirectory() throws Exception {
        JsonNode imported = body(mvc.perform(post(API + "/visits/import-folder").contentType(MediaType.APPLICATION_JSON)
                .content("{\"folder\":\"case-05\",\"visit\":{\"title\":\"Heat pump visit\"}}"))
                .andExpect(status().isCreated()).andReturn());
        String path = API + "/visits/" + imported.path("id").asText();
        JsonNode sources = body(mvc.perform(get(path + "/sources")).andExpect(status().isOk()).andReturn());
        assertThat(sources.size()).isEqualTo(1);
        assertThat(sources.get(0).path("filename").asText()).isEqualTo("transcript.json");
        assertThat(body(mvc.perform(get(path + "/photos")).andExpect(status().isOk()).andReturn()).size()).isEqualTo(5);
        mvc.perform(post(API + "/visits/import-folder").contentType(MediaType.APPLICATION_JSON)
                .content("{\"folder\":\"../\"}")).andExpect(status().isBadRequest());
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void persistsVisitDetailsAndCanRemoveAnEntryWithoutAPriorAnswer() throws Exception {
        JsonNode visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Roof inspection","details":{"scope":"pv","start":"09:00","end":"10:00",
                  "speakers":{"Speaker 1":"Installer"}}}
                """)).andExpect(status().isCreated()).andReturn());
        String path = API + "/visits/" + visit.path("id").asText();
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Roof inspection","address":"Main Street 1"}
                """)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(jsonPath("$.details.start").value("09:00"))
                .andExpect(jsonPath("$.details.speakers['Speaker 1']").value("Installer"));
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Roof inspection","details":{"start":"24:30"}}
                """)).andExpect(status().isBadRequest());
        String field = path + "/items/" + PROPERTY;
        mvc.perform(patch(field).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"filled\",\"value\":\"Semi-detached house\"}")).andExpect(status().isOk());
        mvc.perform(delete(field)).andExpect(status().isOk()).andExpect(jsonPath("$.lockedOverrides").isEmpty());
        mvc.perform(delete(field)).andExpect(status().isOk());
        mvc.perform(get(path + "/checklist/export")).andExpect(jsonPath("$.items['" + PROPERTY + "']").doesNotExist());
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void pitch13LegacyReviewRemainsOpenAfterAnEditAndRestore(
            @Autowired de.pitpath.sitevisit.repositories.VisitRepository visits) throws Exception {
        String path = newPhotoVisit();
        String id = "faf31360-166e-49e0-b2e1-0448c2138fc5";
        var visit = visits.require(java.util.UUID.fromString(path.substring(path.lastIndexOf('/') + 1)));
        var legacy = new FilledItem("2", FillStatus.FILLED, .9, List.of(), null);
        visit.setFilledChecklistJson(json.writeValueAsString(new FilledChecklist(Map.of(id, legacy), List.of())));
        visits.saveAndFlush(visit);
        String field = path + "/items/" + id;
        String answer = "$.items['" + id + "']";
        mvc.perform(get(path + "/checklist")).andExpect(status().isOk())
                .andExpect(jsonPath(answer + ".status").value("needs_human"))
                .andExpect(jsonPath(answer + ".value").doesNotExist());
        mvc.perform(patch(field).contentType(MediaType.APPLICATION_JSON).content("""
                {"status":"filled","value":"2,5°"}
                """)).andExpect(status().isOk());
        mvc.perform(get(path + "/checklist")).andExpect(jsonPath(answer + ".value").value("2,5°"))
                .andExpect(jsonPath("$.lockedOverrides['" + id + "'].original.status").value("needs_human"));
        mvc.perform(delete(field)).andExpect(status().isOk());
        mvc.perform(get(path + "/checklist")).andExpect(jsonPath(answer + ".status").value("needs_human"))
                .andExpect(jsonPath("$.lockedOverrides").isEmpty());
        // The historical result itself is untouched.
        mvc.perform(get(path + "/checklist/export")).andExpect(jsonPath(answer + ".value").value("2"));
    }

    @Test
    void project16DetailsStaySeparateFromLockedAnswersSurviveRerunsAndTransferWithAnIdenticalPhoto(
            @Autowired de.pitpath.sitevisit.repositories.VisitPhotoRepository photos) throws Exception {
        String path = newPhotoVisit();
        String id = attachPhoto(path, "garage.png", "Garage.png", image());
        String route = path + "/photos/" + id;
        String field = "d9a11fbf-48f0-41ce-a06a-4ff3ad12a64b";
        mvc.perform(patch(path + "/items/" + field).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"status":"filled","value":"Other"}
                        """)).andExpect(status().isOk());
        var input = photos.findById(java.util.UUID.fromString(id)).orElseThrow();
        var hints = new SeriesCheck(List.of(), List.of(), List.of(
                new ProjectHint(ProjectFeature.COVERING, "Sheet metal", "Parallel raised seams"),
                new ProjectHint(ProjectFeature.BUILDING, "Garage", "Wide sectional door"),
                new ProjectHint(ProjectFeature.ROOF_SHAPE, "Single plane", "One continuous surface"),
                new ProjectHint(ProjectFeature.OBSTACLE, "Vent", "Pipe on the roof")));
        input.setSeriesCheckJson(json.writeValueAsString(hints));
        photos.saveAndFlush(input);
        var before = body(mvc.perform(get(path + "/checklist")).andExpect(status().isOk()).andReturn());
        var shown = before.path("photoDetails");
        assertThat(shown.size()).isEqualTo(4);
        assertThat(shown.get(0).path("itemId").asText()).isEqualTo(field);
        assertThat(shown.get(1).path("itemId").asText()).isEqualTo(PROPERTY);
        assertThat(shown.get(2).path("itemId").asText()).isEqualTo("1aa2942f-cf3c-4dbc-bd41-354d75390a11");
        assertThat(shown.get(3).path("itemId").asText()).isEqualTo("c492d8da-7a50-4054-b0ee-6a3420847abf");
        String proposal = shown.get(0).path("version").asText();
        String confirm = json.writeValueAsString(Map.of("expectedVersion", proposal, "action", "CONFIRM"));
        String detail = "/details/COVERING";
        mvc.perform(put(newPhotoVisit() + "/photos/" + id + detail).contentType(MediaType.APPLICATION_JSON)
                .content(confirm)).andExpect(status().isNotFound());
        mvc.perform(put(route + detail).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("expectedVersion", proposal, "action", "CONFIRM", "value", "  "))))
                .andExpect(status().isBadRequest());
        var confirmed = body(mvc.perform(put(route + detail).contentType(MediaType.APPLICATION_JSON)
                .content(confirm)).andExpect(status().isOk()).andExpect(jsonPath("$.photoDetails[0].state")
                .value("CONFIRMED")).andReturn());
        var version = confirmed.path("photoDetails").get(0).path("version").asText();
        String edited = json.writeValueAsString(Map.of("expectedVersion", version, "action", "CONFIRM",
                "value", "Standing seam zinc"));
        mvc.perform(put(route + detail).contentType(MediaType.APPLICATION_JSON).content(edited)).andExpect(status().isOk());
        mvc.perform(put(route + detail).contentType(MediaType.APPLICATION_JSON).content(edited)).andExpect(status().isOk());
        mvc.perform(put(route + detail).contentType(MediaType.APPLICATION_JSON).content(confirm)).andExpect(status().isConflict());
        mvc.perform(put(route + "/details/BUILDING").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("expectedVersion", shown.get(1).path("version").asText(),
                        "action", "DISMISS")))).andExpect(status().isOk());
        // Publishing a new series replaces model outputs only.
        input = photos.findById(java.util.UUID.fromString(id)).orElseThrow();
        input.setSeriesCheckJson(null);
        photos.saveAndFlush(input);
        var after = body(mvc.perform(get(path + "/checklist")).andExpect(status().isOk()).andReturn());
        assertThat(after.path("items")).isEqualTo(before.path("items"));
        assertThat(after.path("lockedOverrides")).isEqualTo(before.path("lockedOverrides"));
        assertThat(after.path("photoDetails").size()).isEqualTo(2);
        assertThat(after.path("photoDetails").get(0).path("value").asText()).isEqualTo("Standing seam zinc");
        assertThat(after.path("photoDetails").get(1).path("state").asText()).isEqualTo("DISMISSED");
        String other = attachPhoto(path, "other.png", "Other.png", java.util.Arrays.copyOf(image(), image().length + 1));
        String copy = attachPhoto(path, "copy.png", "Copy.png", image());
        var preview = usage(route);
        assertThat(preview.path("references").toString()).contains("Standing seam zinc").doesNotContain("Garage");
        assertThat(preview.path("identicalOnly").asBoolean()).isTrue();
        String token = preview.path("version").asText();
        mvc.perform(delete(route).param("version", token).param("replacementId", other)).andExpect(status().isConflict());
        mvc.perform(delete(route).param("version", token).param("replacementId", copy))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photoDetails[0].photoId").value(copy))
                .andExpect(jsonPath("$.photoDetails[0].value").value("Standing seam zinc"));
    }

    @Test
    void project16ConflictingDecisionsBlockReplacementBeforeAnyLinksMove(
            @Autowired de.pitpath.sitevisit.repositories.VisitPhotoRepository photos) throws Exception {
        String path = newPhotoVisit();
        String a = attachPhoto(path, "A.png", "First.png", image());
        String b = attachPhoto(path, "B.png", "Second.png", image());
        for (String id : List.of(a, b)) {
            var photo = photos.findById(java.util.UUID.fromString(id)).orElseThrow();
            photo.setSeriesCheckJson(json.writeValueAsString(new SeriesCheck(List.of(), List.of(),
                    List.of(new ProjectHint(ProjectFeature.COVERING, "Metal", "Seams")))));
            photos.saveAndFlush(photo);
            var view = body(mvc.perform(get(path + "/checklist")).andReturn());
            var detail = view.path("photoDetails").get(id.equals(a) ? 0 : 1);
            String change = json.writeValueAsString(Map.of("expectedVersion", detail.path("version").asText(),
                    "action", "CONFIRM", "value", id.equals(a) ? "Zinc" : "Steel"));
            mvc.perform(put(path + "/photos/" + id + "/details/COVERING").contentType(MediaType.APPLICATION_JSON)
                    .content(change)).andExpect(status().isOk());
        }
        String route = path + "/photos/" + b;
        var before = usage(route);
        mvc.perform(delete(route).param("version", before.path("version").asText()).param("replacementId", a))
                .andExpect(status().isConflict());
        assertThat(usage(route)).isEqualTo(before);
        mvc.perform(get(path + "/checklist")).andExpect(jsonPath("$.photos.length()").value(2))
                .andExpect(jsonPath("$.photoDetails[0].value").value("Zinc"))
                .andExpect(jsonPath("$.photoDetails[1].value").value("Steel"));
    }

    @Test
    void photoMarks05AreScopedEditableVersionedAndDoNotTouchTheOriginal() throws Exception {
        String path = newPhotoVisit();
        byte[] bytes = image();
        var saved = body(mvc.perform(multipart(path + "/photos").file(
                new MockMultipartFile("file", "meter.png", "image/png", bytes)))
                .andExpect(status().isCreated()).andReturn());
        String photo = "/photos/" + saved.path("id").asText();
        String route = path + photo + "/marks";
        String initial = """
                {"expectedVersion":0,"marks":[{"x":0.2,"y":0.35,"width":0.42,"height":0.4,"comment":"Meter"}]}
                """;
        for (String invalid : List.of(initial.replace("0.42", "0.91"), initial.replace("Meter", "  "),
                initial.replace("0.35", "-0.1"), initial.replace("0.4,", "0,"), initial.replace("0.42", "null"))) {
            mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(put(newPhotoVisit() + photo + "/marks").contentType(MediaType.APPLICATION_JSON).content(initial))
                .andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content(initial))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.marksVersion").value(1))
                    .andExpect(jsonPath("$.marks[0].x").value(0.2));
        }
        String edit = initial.replace("Meter", "Meter display").replace("0.42", "0.31");
        mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content(edit)).andExpect(status().isConflict());
        mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content(edit.replace("Version\":0","Version\":1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.marksVersion").value(2));
        mvc.perform(get(path + "/checklist")).andExpect(jsonPath("$.photos[0].marks[0].comment").value("Meter display"))
                .andExpect(jsonPath("$.photos[0].marks[0].width").value(0.31));
        mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":2,\"marks\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.marksVersion").value(3));
        mvc.perform(get(path + "/photos")).andExpect(jsonPath("$[0].marks").isEmpty())
                .andExpect(jsonPath("$[0].sha256").value(saved.path("sha256").asText()));
        mvc.perform(get(path + photo + "/content")).andExpect(content().bytes(bytes));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void sourceFilename06aIsALabelAndCannotReplaceThePhotoKeyOrCrossVisits() throws Exception {
        for (String name : List.of("device-first.jpg", "device-second.jpg")) {
            String visit = newPhotoVisit();
            mvc.perform(multipart(visit + "/photos").file(new MockMultipartFile("file", name, "image/png", image()))
                    .param("sourceFilename", "../out.jpg")).andExpect(status().isBadRequest());
            mvc.perform(multipart(visit + "/photos").file(new MockMultipartFile("file", name, "image/png", image()))
                    .param("sourceFilename", "IMG_5430.jpg")).andExpect(status().isCreated());
            mvc.perform(get(visit + "/photos")).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].filename").value(name))
                    .andExpect(jsonPath("$[0].sourceFilename").value("IMG_5430.jpg"));
            mvc.perform(delete(visit)).andExpect(status().isNoContent());
        }
    }

    @Test
    void uploadChecks08RemainIndependentAndRetryUsesTheOriginalInTheSameVisit() throws Exception {
        String path = newPhotoVisit();
        for (String file : List.of("a.png", "b-retry-once.png", "c.png")) {
            mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", file, "image/png", image())))
                    .andExpect(status().isCreated());
        }
        var batch = body(mvc.perform(get(path + "/photos")).andExpect(status().isOk()).andReturn());
        assertThat(batch.size()).isEqualTo(3);
        assertThat(batch.get(0).path("quality").isObject()).isTrue();
        assertThat(batch.get(1).hasNonNull("quality")).isFalse();
        assertThat(batch.get(2).path("quality").path("exactDuplicate").asBoolean()).isTrue();
        String retry = "/photos/" + batch.get(1).path("id").asText() + "/quality";
        mvc.perform(post(newPhotoVisit() + retry)).andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(path + retry)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.quality.likelyDuplicateOf").value("a.png"))
                    .andExpect(jsonPath("$.sha256").value(batch.get(1).path("sha256").asText()));
        }
        var saved = body(mvc.perform(get(path + "/photos")).andReturn());
        assertThat(saved.size()).isEqualTo(3);
        assertThat(saved.get(0)).isEqualTo(batch.get(0));
        assertThat(saved.get(1).path("quality").isObject()).isTrue();
        assertThat(saved.get(2)).isEqualTo(batch.get(2));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void lasso05PreservesSlantedPointsAlongsideExistingRectanglesAcrossEditsAndReplacement() throws Exception {
        String path = newPhotoVisit();
        var id = attachPhoto(path, "roof.png", "Garage.png", image());
        String route = path + "/photos/" + id;
        String link = route + "/marks";
        String points = """
                [{"x":0.1,"y":0.2},{"x":0.5,"y":0.1},{"x":0.9,"y":0.4},{"x":0.3,"y":0.6}]
                """.strip();
        String mixed = """
                {"expectedVersion":0,"marks":[
                 {"x":0.25,"y":0.4,"width":0.1,"height":0.2,"comment":"Hinge"},
                 {"x":0.1,"y":0.1,"width":0.8,"height":0.5,"comment":"Standing seams","points":%s}]}
                """;
        for (String invalid : List.of("[]", "[null,null,null]",
                "[{\"x\":0.1,\"y\":0.1},{\"x\":0.9,\"y\":0.6}]",
                "[{\"x\":0.1,\"y\":0.1},{\"x\":0.5,\"y\":0.35},{\"x\":0.9,\"y\":0.6}]",
                points.replace("0.9", "1.1"), points.replace("0.3", "-0.2"),
                points.replace("0.9", "0.8"), points.replace("0.5", "null"),
                "[" + "{\"x\":0.1,\"y\":0.1},".repeat(256) + points.substring(1))) {
            mvc.perform(put(link).contentType(MediaType.APPLICATION_JSON).content(mixed.formatted(invalid)))
                    .andExpect(status().isBadRequest());
        }
        String payload = mixed.formatted(points);
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(put(link).contentType(MediaType.APPLICATION_JSON).content(payload))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.marksVersion").value(1))
                    .andExpect(jsonPath("$.marks[0].points").doesNotExist())
                    .andExpect(jsonPath("$.marks[1].points.length()").value(4));
        }
        String revised = payload.replace("0.3,", "0.32,").replace("Standing seams", "Roof edge");
        mvc.perform(put(link).contentType(MediaType.APPLICATION_JSON).content(revised)).andExpect(status().isConflict());
        mvc.perform(put(link).contentType(MediaType.APPLICATION_JSON).content(revised.replace("Version\":0", "Version\":1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.marksVersion").value(2));
        String copy = attachPhoto(path, "other.png", "Copy.png", image());
        mvc.perform(delete(route).param("version", usage(route).path("version").asText()).param("replacementId", copy))
                .andExpect(status().isOk());
        var saved = body(mvc.perform(get(path + "/checklist")).andExpect(status().isOk()).andReturn());
        assertThat(saved.path("photos").get(0).path("marks")).isEqualTo(json.readTree(revised).path("marks"));
        mvc.perform(get(path + "/photos/" + copy + "/content")).andExpect(content().bytes(image()));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    private String attachPhoto(String path, String key, String label, byte[] bytes) throws Exception {
        var saved = body(mvc.perform(multipart(path + "/photos").file(
                new MockMultipartFile("file", key, "image/png", bytes)).param("sourceFilename", label))
                .andExpect(status().isCreated()).andReturn());
        return saved.path("id").asText();
    }

    private JsonNode usage(String photo) throws Exception {
        return body(mvc.perform(get(photo + "/usage")).andExpect(status().isOk()).andReturn());
    }

    @Test
    void deletion14RequiresFreshPreviewAndNeverResurrectsAnOfflineCopy() throws Exception {
        String path = newPhotoVisit();
        var key = attachPhoto(path, "old.png", "IMG_42.png", image());
        String route = path + "/photos/" + key;
        var preview = usage(route);
        assertThat(preview.path("references")).isEmpty();
        mvc.perform(get(newPhotoVisit() + "/photos/" + key + "/usage")).andExpect(status().isNotFound());
        String other = attachPhoto(path, "new.png", "IMG_43.png", image());
        mvc.perform(delete(route).param("version", preview.path("version").asText()))
                .andExpect(status().isConflict());
        mvc.perform(get(route + "/content")).andExpect(status().isOk()).andExpect(content().bytes(image()));
        mvc.perform(delete(route).param("version", usage(route).path("version").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photos.length()").value(1))
                .andExpect(jsonPath("$.retiredPhotoLinks['old.png']").value(""))
                .andExpect(jsonPath("$.photos[0].quality.likelyDuplicateOf").doesNotExist());
        mvc.perform(get(route + "/content")).andExpect(status().isNotFound());
        mvc.perform(get(path + "/photos/" + other + "/content")).andExpect(content().bytes(image()));
        mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", "old.png", "image/png", image())))
                .andExpect(status().isConflict());
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    @Test
    void replacing14TransfersLinksAndMarksTogetherAndRejectsUnsafeTargets() throws Exception {
        String path = newPhotoVisit();
        String other = newPhotoVisit();
        byte[] bytes = image();
        String a = attachPhoto(path, "A.png", "First.png", bytes);
        String b = attachPhoto(path, "B.png", "Second view.png", bytes);
        String c = attachPhoto(path, "C.png", "Third.png", java.util.Arrays.copyOf(bytes, bytes.length + 1));
        String d = attachPhoto(other, "D.png", "First.png", bytes);
        String route = path + "/photos/" + b;
        String field = "2541a74d-d6fb-4c29-b866-1a159bdac688";
        String slot = "99f5a523-c637-4204-a0f9-2b7cf5a1cb3f";
        mvc.perform(patch(path + "/items/" + field).contentType(MediaType.APPLICATION_JSON).content("""
                {"value":{"%s":["A.png","B.png"]},"status":"filled",
                 "evidence":[{"type":"photo","file":"B.png"},{"type":"photo","file":"A.png"}]}
                """.formatted(slot))).andExpect(status().isOk());
        mvc.perform(put(path + "/items/" + PROPERTY + "/reminder").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"CHECK_PHOTO\",\"photo\":\"B.png\"}")).andExpect(status().isOk());
        mvc.perform(put(route + "/marks").contentType(MediaType.APPLICATION_JSON).content("""
                {"expectedVersion":0,"marks":[{"x":0.1,"y":0.2,"width":0.3,"height":0.4,"comment":"Meter"}]}
                """)).andExpect(status().isOk());
        String before = usage(route).path("version").asText();
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "note.txt",
                "text/plain", "See Second view.png".getBytes())).param("photoId", b)).andExpect(status().isCreated());
        var preview = usage(route);
        assertThat(preview.path("references").toString()).contains("Answer", "Photo note", "Mark 1", "Reminder");
        assertThat(preview.path("identicalOnly").asBoolean()).isTrue();
        String version = preview.path("version").asText();
        mvc.perform(delete(route).param("version", before).param("replacementId", a)).andExpect(status().isConflict());
        mvc.perform(delete(route).param("version", version)).andExpect(status().isConflict());
        mvc.perform(delete(route).param("version", version).param("replacementId", d)).andExpect(status().isNotFound());
        mvc.perform(delete(route).param("version", version).param("replacementId", c)).andExpect(status().isConflict());
        assertThat(usage(route)).isEqualTo(preview);
        mvc.perform(get(path + "/sources")).andExpect(jsonPath("$[0].photoFilename").value("B.png"));
        var result = body(mvc.perform(delete(route).param("version", version).param("replacementId", a))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photos.length()").value(2))
                .andExpect(jsonPath("$.photos[0].marks[0].comment").value("Meter"))
                .andExpect(jsonPath("$.photos[0].marksVersion").value(1)).andReturn());
        assertThat(result.path("items").path(field).path("value").path(slot).toString()).isEqualTo("[\"A.png\"]");
        assertThat(result.path("items").path(field).path("evidence").size()).isEqualTo(1);
        assertThat(result.path("items").path(field).path("evidence").get(0).path("file").asText()).isEqualTo("A.png");
        assertThat(result.path("retiredPhotoLinks").path("Second view.png").asText()).isEqualTo("A.png");
        assertThat(result.path("fieldReminders").path(PROPERTY).path("photo").asText()).isEqualTo("A.png");
        mvc.perform(get(path + "/sources")).andExpect(jsonPath("$[0].photoFilename").value("A.png"))
                .andExpect(jsonPath("$[0].text").value("See Second view.png"));
        assertThat(usage(path + "/photos/" + a).path("references").size()).isGreaterThanOrEqualTo(4);
        mvc.perform(delete(path)).andExpect(status().isNoContent());
        mvc.perform(delete(other)).andExpect(status().isNoContent());
    }

    @Test
    void deletion14ProtectsHumanFilenamesAndFollowsFurtherReplacementsWithoutRewritingNotes() throws Exception {
        String path = newPhotoVisit();
        String a = attachPhoto(path, "A.png", "IMG_1.png", image());
        String b = attachPhoto(path, "B.png", "IMG_2.png", image());
        String c = attachPhoto(path, "C.png", "IMG_3.png", image());
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "details.txt",
                "text/plain", "IMG_1.png shows the meter.".getBytes()))).andExpect(status().isCreated());
        for (String[] pair : List.of(new String[]{a, b}, new String[]{b, c})) {
            String route = path + "/photos/" + pair[0];
            var preview = usage(route);
            assertThat(preview.path("references").toString()).contains("details.txt");
            mvc.perform(delete(route).param("version", preview.path("version").asText()).param("replacementId", pair[1]))
                    .andExpect(status().isOk());
        }
        var links = body(mvc.perform(get(path + "/checklist")).andReturn()).path("retiredPhotoLinks");
        for (String name : List.of("IMG_1.png", "A.png", "B.png")) {
            assertThat(links.path(name).asText()).isEqualTo("C.png");
        }
        mvc.perform(get(path + "/sources")).andExpect(jsonPath("$[0].text").value("IMG_1.png shows the meter."));
        mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", "other.png", "image/png", image()))
                .param("sourceFilename", "img_1.png")).andExpect(status().isConflict());
        String e = attachPhoto(path, "E.png", "IMG_3.png", image());
        mvc.perform(multipart(path + "/documents").file(new MockMultipartFile("file", "unclear.txt",
                "text/plain", "IMG_3.png".getBytes()))).andExpect(status().isCreated());
        String route = path + "/photos/" + e;
        var ambiguous = usage(route);
        assertThat(ambiguous.path("blocked").asText()).contains("more than one photo");
        mvc.perform(delete(route).param("version", ambiguous.path("version").asText()).param("replacementId", c))
                .andExpect(status().isConflict());
        mvc.perform(delete(path)).andExpect(status().isNoContent());
    }

    private String newPhotoVisit() throws Exception {
        var visit = body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Photo inspection\"}")).andExpect(status().isCreated()).andReturn());
        return API + "/visits/" + visit.path("id").asText();
    }

    private String queue(String visitPath, boolean incremental) throws Exception {
        JsonNode queued = body(mvc.perform(post(visitPath + "/runs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"incremental\":" + incremental + "}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED")).andReturn());
        return visitPath + "/runs/" + queued.path("id").asText();
    }

    private JsonNode waitForRun(String path) throws Exception {
        await().atMost(Duration.ofSeconds(8)).until(() -> {
            String state = body(mvc.perform(get(path)).andReturn()).path("status").asText();
            return state.equals("COMPLETED") || state.equals("FAILED") || state.equals("SUPERSEDED");
        });
        return body(mvc.perform(get(path)).andExpect(status().isOk()).andReturn());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private byte[] image() throws Exception {
        var image = new BufferedImage(18, 12, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(Color.GRAY);
        graphics.fillRect(0, 0, 18, 12);
        graphics.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static class StageStubs {
        final AtomicInteger analyzed = new AtomicInteger();
        final AtomicInteger synthesized = new AtomicInteger();
        final AtomicInteger transcriptions = new AtomicInteger();
        final CountDownLatch newPhotoStarted = new CountDownLatch(1);
        final CountDownLatch textWhilePaused = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        volatile boolean pauseNewPhoto;
    }

    @TestConfiguration
    static class Configuration {

        @Bean
        StageStubs stageStubs() {
            return new StageStubs();
        }

        @Bean
        @Primary
        PhotoPreProcessor fixturePreprocessor(de.pitpath.sitevisit.pipeline.impl.DefaultPhotoPreProcessor delegate) {
            var attempts = new AtomicInteger();
            return inputs -> {
                if (inputs.size() == 1 && inputs.getFirst().filename().equals("b-retry-once.png")
                        && attempts.getAndIncrement() == 0) throw new IllegalStateException("Transient check failure");
                return delegate.preProcess(inputs);
            };
        }

        @Bean
        @Primary
        PhotoTriageAnalyzer fixtureTriage(StageStubs stages) {
            return (checklist, photo, stats, trace) -> {
                stages.analyzed.incrementAndGet();
                if (stages.pauseNewPhoto && "new.png".equals(photo.filename())) {
                    stages.newPhotoStarted.countDown();
                    try {
                        if (!stages.resume.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("Test stalled");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                return new PhotoObservation(photo.filename(), photo.sha256(), true, null, false, null, List.of(),
                        "other", List.of(), "Visit photo", List.of(), List.of(), List.of(), false, .9, stats);
            };
        }

        @Bean
        TextClaimExtractor fixtureText(StageStubs stages) {
            TextClaimExtractor stub = mock(TextClaimExtractor.class);
            when(stub.strategyName()).thenReturn("fixture");
            when(stub.extract(any(), any(), anyList(), any())).thenAnswer(call -> {
                if (stages.pauseNewPhoto) stages.textWhilePaused.countDown();
                return new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of());
            });
            return stub;
        }

        @Bean
        ChecklistSynthesizer fixtureSynthesis(StageStubs stages) {
            ChecklistSynthesizer stub = mock(ChecklistSynthesizer.class);
            when(stub.strategyName()).thenReturn("fixture");
            when(stub.synthesize(any())).thenAnswer(invocation -> {
                stages.synthesized.incrementAndGet();
                SynthesisContext context = invocation.getArgument(0);
                context.audit().recordSeries(Map.of("cabinet.png", new SeriesCheck(List.of("glare"), List.of("exposure"))));
                assertThat(context.extraDocuments()).extracting(ExtraDocument::filename)
                        .containsExactly("extra/email.txt", "extra/memo.wav");
                assertThat(context.extraDocuments()).extracting(ExtraDocument::text)
                        .containsExactly("Operator note for photo cabinet.png\nThe meter is in the basement.",
                                "Operator note for photo cabinet.png\nIn this photo the meter is on the left.");
                return new FilledChecklist(Map.of(PROPERTY, new FilledItem("Single-family house", FillStatus.FILLED,
                        .9, List.of(Evidence.transcript(0, "It's a single-family house.")), null)), List.of());
            });
            return stub;
        }

        @Bean
        SpeechTranscriber fixtureTranscriber(StageStubs stages) {
            SpeechTranscriber stub = mock(SpeechTranscriber.class);
            when(stub.strategyName()).thenReturn("fixture");
            when(stub.transcribe(any(), anyString(), anyString(), any())).thenAnswer(invocation -> {
                stages.transcriptions.incrementAndGet();
                return "In this photo the meter is on the left.";
            });
            return stub;
        }

        @Bean
        @Primary
        FollowUpGenerator fixtureFollowUp(de.pitpath.sitevisit.checklist.ChecklistEngine engine) {
            var offline = new de.pitpath.sitevisit.pipeline.impl.OpenAiFollowUpGenerator(
                    mock(de.pitpath.sitevisit.ai.OpenAiClient.class), null, engine);
            return (checklist, fill, recipient, customer, language, questions, trace) -> questions != null
                    ? offline.generate(checklist, fill, recipient, customer, language, questions, trace)
                    : new FollowUpDraft(recipient, "Visit follow-up", "Please upload a roof photo.", List.of("Roof photo"));
        }
    }
}
