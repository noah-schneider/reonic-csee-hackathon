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
        mvc.perform(post(path + "/documents").contentType(MediaType.APPLICATION_JSON).content("""
                {"filename":"email.txt","text":"The meter is in the basement."}
                """)).andExpect(status().isCreated()).andExpect(jsonPath("$.filename").value("extra/email.txt"));
        mvc.perform(multipart(path + "/audio").file(new MockMultipartFile("file", "memo.wav", "audio/wav", new byte[]{1, 2})))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.text").doesNotExist());

        String firstRun = queue(path, false);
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
        assertThat(sourceList.get(2).path("text").asText()).isEqualTo("Transcribed note");
        assertThat(stages.transcriptions.get()).isEqualTo(1);
        JsonNode listed = body(mvc.perform(get(path + "/photos")).andExpect(status().isOk()).andReturn());
        assertThat(listed.get(0).path("observation").path("summary").asText()).isEqualTo("Visit photo");
        String initialAnalyzedAt = listed.get(0).path("analyzedAt").asText();

        mvc.perform(multipart(path + "/photos").file(new MockMultipartFile("file", "new.png", "image/png", image)))
                .andExpect(status().isCreated());
        stages.pauseNewPhoto = true;
        String nextRun = queue(path, true);
        try {
            assertThat(stages.newPhotoStarted.await(5, TimeUnit.SECONDS)).isTrue();
            mvc.perform(post(path + "/runs").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isConflict()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
            mvc.perform(patch(path + "/items/" + PROPERTY).contentType(MediaType.APPLICATION_JSON).content("""
                    {"value":"Semi-detached house","status":"filled","note":"Confirmed on site"}
                    """)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.lockedOverrides['" + PROPERTY + "'].locked").value(true))
                    .andExpect(jsonPath("$.completion.filledItems").value(1));
        } finally {
            stages.resume.countDown();
        }
        assertThat(waitForRun(nextRun).path("status").asText()).isEqualTo("COMPLETED");
        mvc.perform(get(path + "/checklist/export")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items['" + PROPERTY + "'].value").value("Semi-detached house"));
        mvc.perform(get(path + "/photos")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].analyzedAt").value(initialAnalyzedAt))
                .andExpect(jsonPath("$[1].observation.filename").value("new.png"));
        assertThat(stages.analyzed.get()).isEqualTo(2);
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

    private String queue(String visitPath, boolean incremental) throws Exception {
        JsonNode queued = body(mvc.perform(post(visitPath + "/runs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"incremental\":" + incremental + "}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED")).andReturn());
        return visitPath + "/runs/" + queued.path("id").asText();
    }

    private JsonNode waitForRun(String path) throws Exception {
        await().atMost(Duration.ofSeconds(8)).until(() -> {
            String state = body(mvc.perform(get(path)).andReturn()).path("status").asText();
            return state.equals("COMPLETED") || state.equals("FAILED");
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
        final AtomicInteger transcriptions = new AtomicInteger();
        final CountDownLatch newPhotoStarted = new CountDownLatch(1);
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
        TextClaimExtractor fixtureText() {
            TextClaimExtractor stub = mock(TextClaimExtractor.class);
            when(stub.strategyName()).thenReturn("fixture");
            when(stub.extract(any(), any(), anyList(), any())).thenReturn(
                    new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of()));
            return stub;
        }

        @Bean
        ChecklistSynthesizer fixtureSynthesis() {
            ChecklistSynthesizer stub = mock(ChecklistSynthesizer.class);
            when(stub.strategyName()).thenReturn("fixture");
            when(stub.synthesize(any())).thenAnswer(invocation -> {
                SynthesisContext context = invocation.getArgument(0);
                assertThat(context.extraDocuments()).extracting(ExtraDocument::filename)
                        .containsExactly("extra/email.txt", "extra/memo.wav");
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
                return "Transcribed note";
            });
            return stub;
        }

        @Bean
        @Primary
        FollowUpGenerator fixtureFollowUp() {
            return (checklist, fill, recipient, customer, language, trace) ->
                    new FollowUpDraft(recipient, "Visit follow-up", "Please upload a roof photo.", List.of("Roof photo"));
        }
    }
}
