package de.pitpath.sitevisit.customerchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.AgentTurn;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.Ask;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.TopicUpdate;
import de.pitpath.sitevisit.customerchat.agent.OpenAiCustomerChatAgent;
import de.pitpath.sitevisit.customerchat.funding.HeatingType;
import de.pitpath.sitevisit.customerchat.funding.IncomeBand;
import de.pitpath.sitevisit.pipeline.PipelineOrchestrator;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The conversation state machine end to end over HTTP. No model calls: the model agent is a mock. */
@SpringBootTest(properties = {"app.customer-chat.agent=auto", "app.customer-chat.reply-delay-seconds=0"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerChatIT {

    private static final String API = "/api/v1/visits/";
    @TempDir static Path storageDir;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired FundingBackOfficeService backOffice;
    @Autowired CustomerMessageRepository messageRepository;
    @MockitoBean PipelineOrchestrator pipeline;
    @MockitoBean OpenAiCustomerChatAgent openAi;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.content-storage.local-dir", storageDir::toString);
    }

    @Test
    void asksBackOnceThenHandsQuotedAnswersToTheChecklist() throws Exception {
        String visit = visit("hp");
        List<String> topics = topics(visit, "Meter number", "Meter reading 1.8.0", "Hot water supply");
        JsonNode draft = send(API + visit + "/customer-chat", """
                {"topics":%s,"includeFunding":false,"language":"de"}""".formatted(json.writeValueAsString(topics)), 201);
        String chat = draft.path("id").asText();
        assertThat(draft.path("status").asText()).isEqualTo("draft");
        assertThat(draft.path("draftMessage").asText())
                .startsWith("Guten Tag, vielen Dank für den Termin!")
                .contains("1. Könnten Sie mir Ihre Stromzählernummer schicken?")
                .contains("3. Wie wird bei Ihnen aktuell das Warmwasser erwärmt?")
                .doesNotContain("Förderung");
        assertThat(draft.path("messages")).isEmpty();
        // Nothing leaves before approval, and the customer side cannot answer yet.
        mvc.perform(customer(chat, "Hallo")).andExpect(status().isConflict());

        JsonNode active = send(API + visit + "/customer-chat/" + chat + "/approve", "{}", 200);
        assertThat(active.path("status").asText()).isEqualTo("active");
        assertThat(active.path("messages").get(0).path("text").asText()).isEqualTo(draft.path("draftMessage").asText());
        mvc.perform(post(API + visit + "/customer-chat/" + chat + "/approve").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());

        mvc.perform(customer(chat, "Die Zählernummer ist 1EMH0012345678.").file(photo("dark.jpg", true)))
                .andExpect(status().isOk());
        JsonNode afterFirst = read(API + visit + "/customer-chat/" + chat);
        assertThat(topic(afterFirst, "Meter number").path("status").asText()).isEqualTo("answered");
        assertThat(topic(afterFirst, "Meter number").path("answer").asText()).contains("1EMH0012345678");
        assertThat(topic(afterFirst, "Meter reading 1.8.0").path("status").asText()).isEqualTo("asked_again");
        assertThat(topic(afterFirst, "Meter reading 1.8.0").path("reason").asText()).isEqualTo("Photo too dark to read");
        assertThat(topic(afterFirst, "Hot water supply").path("status").asText()).isEqualTo("waiting");
        assertThat(afterFirst.path("followUpRounds").asInt()).isEqualTo(1);
        String followUp = lastOutbound(afterFirst);
        assertThat(followUp).startsWith("Danke! Zwei Punkte fehlen uns noch:")
                .contains("zu dunkel").contains("Warmwasser").doesNotContain("Zählernummer schicken");

        mvc.perform(customer(chat, "Warmwasser kommt über den Gaskessel.").file(photo("meter.jpg", false)))
                .andExpect(status().isOk());
        JsonNode done = read(API + visit + "/customer-chat/" + chat);
        assertThat(done.path("status").asText()).isEqualTo("completed");
        assertThat(done.path("topics").findValuesAsText("status")).containsOnly("answered");
        assertThat(lastOutbound(done)).startsWith("Vielen Dank, damit haben wir alles");
        assertThat(done.path("followUpRounds").asInt()).isEqualTo(1);
        // The dark photo was rejected; only the readable one stays attached to the answer.
        assertThat(topic(done, "Meter reading 1.8.0").path("photos")).hasSize(1);
        assertThat(topic(done, "Meter reading 1.8.0").path("photos").get(0).asText()).endsWith("-2.jpg");
        String sourceName = done.path("sourceFilename").asText();
        assertThat(sourceName).startsWith("extra/Customer WhatsApp answers, ");

        JsonNode source = null;
        for (JsonNode s : read(API + visit + "/sources")) if (s.path("filename").asText().equals(sourceName)) source = s;
        assertThat(source).isNotNull();
        assertThat(source.path("sourceType").asText()).isEqualTo("EXTRA_DOCUMENT");
        assertThat(source.path("text").asText())
                .contains("Customer: \"Die Zählernummer ist 1EMH0012345678.\"")
                .contains("Customer: \"Warmwasser kommt über den Gaskessel.\"")
                .contains("Reported by the customer");
        assertThat(read(API + visit + "/photos").findValuesAsText("filename")).hasSize(2)
                .allMatch(name -> name.startsWith("whatsapp-"));
        verify(pipeline, atLeastOnce()).queueAfterUpload(any());

        // After completion the assistant stays quiet; the message is still kept for the consultant.
        int before = done.path("messages").size();
        mvc.perform(customer(chat, "Ach, und danke!")).andExpect(status().isOk());
        JsonNode later = read(API + visit + "/customer-chat/" + chat);
        assertThat(later.path("messages").size()).isEqualTo(before + 1);
        assertThat(later.path("messages").get(before).path("direction").asText()).isEqualTo("inbound");
    }

    @Test
    void stopsAfterTwoFollowUpsAndLeavesTheRestForReview() throws Exception {
        String visit = visit("hp");
        List<String> topics = topics(visit, "Meter number", "Meter reading 1.8.0");
        String chat = send(API + visit + "/customer-chat", """
                {"topics":%s,"language":"en"}""".formatted(json.writeValueAsString(topics)), 201).path("id").asText();
        assertThat(read(API + visit + "/customer-chat/" + chat).path("draftMessage").asText()).startsWith("Hello, thanks for the visit!");
        send(API + visit + "/customer-chat/" + chat + "/approve", "{}", 200);
        mvc.perform(customer(chat, "Hello!")).andExpect(status().isOk());
        mvc.perform(customer(chat, null).file(photo("dark1.jpg", true))).andExpect(status().isOk());
        JsonNode second = read(API + visit + "/customer-chat/" + chat);
        assertThat(second.path("followUpRounds").asInt()).isEqualTo(2);
        assertThat(lastOutbound(second)).startsWith("Thanks! Two things are still missing:").contains("too dark");
        mvc.perform(customer(chat, null).file(photo("dark2.jpg", true))).andExpect(status().isOk());

        JsonNode done = read(API + visit + "/customer-chat/" + chat);
        assertThat(done.path("status").asText()).isEqualTo("completed");
        assertThat(done.path("followUpRounds").asInt()).isEqualTo(2);
        assertThat(topic(done, "Meter number").path("status").asText()).isEqualTo("missing");
        assertThat(topic(done, "Meter reading 1.8.0").path("status").asText()).isEqualTo("needs_review");
        assertThat(topic(done, "Meter reading 1.8.0").path("reason").asText()).isEqualTo("Photo too dark to read");
        assertThat(lastOutbound(done)).startsWith("Thanks for your answers! We'll sort out the rest");
        long followUps = 0;
        for (JsonNode m : done.path("messages")) if (m.path("direction").asText().equals("outbound")) followUps++;
        assertThat(followUps).isEqualTo(4); // questions, two follow-ups, thanks
        String text = source(visit, done.path("sourceFilename").asText());
        assertThat(text).contains("Status: needs review. Photo too dark to read").contains("Status: no answer from the customer");
    }

    @Test
    void fundingAnswersNeverReachConsultantFacingApis() throws Exception {
        String visit = visit("hp");
        List<String> topics = topics(visit, "Meter number");
        JsonNode draft = send(API + visit + "/customer-chat", """
                {"topics":%s,"includeFunding":true}""".formatted(json.writeValueAsString(topics)), 201);
        String chat = draft.path("id").asText();
        assertThat(draft.path("draftMessage").asText()).contains("KfW-Förderung");
        assertThat(draft.path("funding").path("line").asText()).isEqualTo("Funding check follows the open points");
        send(API + visit + "/customer-chat/" + chat + "/approve", "{}", 200);
        mvc.perform(customer(chat, "Zählernummer: 1EMH0012345678")).andExpect(status().isOk());
        assertThat(read(API + visit + "/customer-chat/" + chat).path("status").asText()).isEqualTo("funding");

        // Owner-occupier, permit > 5 years, one home, working oil heating, income as an amount, no child.
        for (String reply : List.of("1", "1", "1", "Ölheizung", "1", "ca. 38.000 € brutto", "2")) {
            mvc.perform(customer(chat, reply)).andExpect(status().isOk());
        }
        JsonNode done = read(API + visit + "/customer-chat/" + chat);
        assertThat(done.path("status").asText()).isEqualTo("completed");
        assertThat(done.path("funding").path("line").asText()).isEqualTo("Funding check completed · approx. €19,600");
        assertThat(done.path("funding").path("totalEur").asInt()).isEqualTo(19_600);
        List<String> redacted = done.path("messages").findValuesAsText("text").stream()
                .filter(t -> t.startsWith("Funding check")).toList();
        assertThat(redacted).containsExactly("Funding check answered · answers hidden");

        var stored = backOffice.answersFor(UUID.fromString(chat)).orElseThrow();
        assertThat(stored.getIncomeBand()).isEqualTo(IncomeBand.UP_TO_40K);
        assertThat(stored.getHeatingType()).isEqualTo(HeatingType.OIL);
        assertThat(stored.getEstimateAmountEur()).isEqualTo(19_600);
        assertThat(stored.toString()).doesNotContain("UP_TO_40K");

        List<String> forbidden = List.of("UP_TO_40K", "38.000", "38000", "40.000", "40,000", "Ölheizung", "OIL",
                "Einkommen", "income", "Kindergeld", "70 %", "(70", "OWNER_OCCUPIER");
        List<String> paths = List.of("", "/checklist", "/checklist/export", "/sources", "/photos", "/customer-chat",
                "/customer-chat/" + chat);
        List<String> bodies = new ArrayList<>();
        for (String path : paths) bodies.add(raw(API + visit + path));
        bodies.add(raw("/api/v1/visits"));

        // The planner handover shows the expected total and nothing else: not in its JSON, page or PDF.
        // (Its paperwork list names the generic KfW documents, so "income" itself may appear there.)
        String token = send(API + visit + "/handover/share", "{}", 200).path("share").path("token").asText();
        List<String> handover = new ArrayList<>();
        handover.add(raw(API + visit + "/handover"));
        String page = raw("/handover/" + token);
        assertThat(page).contains("Expected KfW heat pump grant").contains("19.600 €");
        handover.add(page);
        byte[] pdf = mvc.perform(get("/handover/" + token + ".pdf")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var doc = org.apache.pdfbox.Loader.loadPDF(pdf)) {
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
            assertThat(text).contains("Expected KfW heat pump grant", "19.600 €");
            handover.add(text);
        }
        List<String> personal = new ArrayList<>(List.of("38.000", "38000", "40.000", "40,000", "bis 40", "up to 40",
                "Ölheizung", "OWNER_OCCUPIER", "Kindergeld", "70 %", "(70", "UP_TO"));
        for (IncomeBand band : IncomeBand.values()) personal.add(band.name());
        for (String body : handover) {
            for (String word : personal) assertThat(body).as("handover leaks %s", word).doesNotContain(word);
        }
        for (String body : bodies) {
            for (String word : forbidden) assertThat(body).as("consultant API leaks %s", word).doesNotContain(word);
        }
        // The raw funding replies were never stored, not even for the customer's own phone view.
        assertThat(raw("/demo/whatsapp/" + chat + "/messages")).doesNotContain("38.000").doesNotContain("Ölheizung");
        assertThat(messageRepository.findAll()).noneMatch(m -> m.getBody() != null && m.getBody().contains("38.000"));
        // The customer still receives the estimate in the chat.
        assertThat(raw("/demo/whatsapp/" + chat + "/messages")).contains("Ihre Förderung: ca. 19.600 € (70 %)");
    }

    @Test
    void modelOutputIsValidatedAgainstTheSelectedTopics() throws Exception {
        String visit = visit("hp");
        List<String> topics = topics(visit, "Meter number", "Hot water supply");
        when(openAi.available()).thenReturn(true);
        when(openAi.name()).thenReturn("openai");
        when(openAi.interpret(any())).thenReturn(new AgentTurn(
                List.of(new TopicUpdate("not-selected", "answered", "x", "x", List.of(), null),
                        new TopicUpdate(topics.get(0), "answered", "1EMH0012345678", "a quote the customer never wrote", List.of(), null)),
                List.of(new Ask(topics.get(1), "Unser Angebot kostet 20.000 €, wann passt die Montage?"),
                        new Ask("internal-item", "Ist der Zählerschrank laut interner Notiz in Ordnung?"))));
        String chat = send(API + visit + "/customer-chat", """
                {"topics":%s}""".formatted(json.writeValueAsString(topics)), 201).path("id").asText();
        send(API + visit + "/customer-chat/" + chat + "/approve", "{}", 200);
        mvc.perform(customer(chat, "Zählernummer 1EMH0012345678")).andExpect(status().isOk());
        JsonNode view = read(API + visit + "/customer-chat/" + chat);
        assertThat(view.path("agent").asText()).isEqualTo("openai");
        assertThat(view.path("topics")).hasSize(2);
        assertThat(topic(view, "Meter number").path("status").asText()).isEqualTo("answered");
        String followUp = lastOutbound(view);
        assertThat(followUp).isEqualTo("Danke! Eine Sache fehlt uns noch:\n\nWie wird bei Ihnen aktuell das Warmwasser erwärmt?");
        verify(openAi).interpret(any());

        // A failing model call falls back to the rules instead of stalling the chat.
        when(openAi.interpret(any())).thenThrow(new IllegalStateException("model down"));
        mvc.perform(customer(chat, "Warmwasser über einen Durchlauferhitzer.")).andExpect(status().isOk());
        assertThat(read(API + visit + "/customer-chat/" + chat).path("status").asText()).isEqualTo("completed");
        String text = source(visit, read(API + visit + "/customer-chat/" + chat).path("sourceFilename").asText());
        assertThat(text).contains("Customer: \"Zählernummer 1EMH0012345678\"").doesNotContain("never wrote");
    }

    @Test
    void validatesSelectionAndAllowsOnlyOneRunningChat() throws Exception {
        String visit = visit("pv");
        mvc.perform(post(API + visit + "/customer-chat").contentType(MediaType.APPLICATION_JSON).content("{\"topics\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(API + visit + "/customer-chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"topics\":[\"not-a-customer-question\"]}")).andExpect(status().isConflict());
        mvc.perform(post(API + visit + "/customer-chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"topics\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"]}")).andExpect(status().isBadRequest());
        mvc.perform(get(API + visit + "/customer-chat")).andExpect(status().isNoContent());

        // PV only: the funding check is just the note that there is no federal grant.
        String chat = send(API + visit + "/customer-chat", "{\"includeFunding\":true}", 201).path("id").asText();
        JsonNode done = send(API + visit + "/customer-chat/" + chat + "/approve", "{\"message\":\"Hallo Anna, kurze Info zur Förderung.\"}", 200);
        assertThat(done.path("status").asText()).isEqualTo("completed");
        assertThat(done.path("funding").path("status").asText()).isEqualTo("pv_only");
        assertThat(done.path("messages").get(0).path("text").asText()).isEqualTo("Hallo Anna, kurze Info zur Förderung.");
        assertThat(raw("/demo/whatsapp/" + chat + "/messages")).contains("Für PV gibt es keinen Bundeszuschuss; regionale Programme sind möglich.");

        List<String> topics = topics(visit, "Meter number");
        String running = send(API + visit + "/customer-chat", "{\"topics\":%s}".formatted(json.writeValueAsString(topics)), 201).path("id").asText();
        send(API + visit + "/customer-chat/" + running + "/approve", "{}", 200);
        mvc.perform(post(API + visit + "/customer-chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"topics\":%s}".formatted(json.writeValueAsString(topics)))).andExpect(status().isConflict());
        JsonNode closed = send(API + visit + "/customer-chat/" + running + "/close", "{}", 200);
        assertThat(closed.path("status").asText()).isEqualTo("closed");
        assertThat(closed.path("topics").get(0).path("status").asText()).isEqualTo("missing");
        assertThat(read(API + visit + "/customer-chat").path("id").asText()).isEqualTo(running);
        mvc.perform(get("/demo/whatsapp/" + running)).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ helpers

    private String visit(String scope) throws Exception {
        return send("/api/v1/visits", """
                {"title":"Heat pump visit","customerName":"Anna Schneider","visitDate":"2026-12-11","details":{"scope":"%s"}}
                """.formatted(scope), 201).path("id").asText();
    }

    private List<String> topics(String visit, String... labels) throws Exception {
        JsonNode questions = read(API + visit + "/checklist").path("followUpQuestions");
        List<String> ids = new ArrayList<>();
        for (String label : labels) {
            String id = null;
            for (JsonNode q : questions) if (q.path("label").asText().equals(label)) id = q.path("id").asText();
            assertThat(id).as("follow-up question %s", label).isNotNull();
            ids.add(id);
        }
        return ids;
    }

    private static JsonNode topic(JsonNode view, String label) {
        for (JsonNode t : view.path("topics")) if (t.path("label").asText().equals(label)) return t;
        throw new AssertionError("No topic " + label);
    }

    private static String lastOutbound(JsonNode view) {
        String last = null;
        for (JsonNode m : view.path("messages")) if (m.path("direction").asText().equals("outbound")) last = m.path("text").asText();
        return last;
    }

    private String source(String visit, String filename) throws Exception {
        for (JsonNode s : read(API + visit + "/sources")) if (s.path("filename").asText().equals(filename)) return s.path("text").asText();
        throw new AssertionError("No source " + filename);
    }

    private MockMultipartHttpServletRequestBuilder customer(String chat, String text) {
        var request = multipart("/demo/whatsapp/" + chat + "/messages");
        if (text != null) request.param("text", text);
        return request;
    }

    private static MockMultipartFile photo(String name, boolean dark) throws Exception {
        var image = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        var random = new Random(name.hashCode());
        for (int x = 0; x < 320; x++) {
            for (int y = 0; y < 240; y++) {
                int v = dark ? random.nextInt(8) : random.nextInt(256);
                image.setRGB(x, y, new Color(v, v, v).getRGB());
            }
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return new MockMultipartFile("files", name, "image/jpeg", out.toByteArray());
    }

    private JsonNode send(String path, String body, int expected) throws Exception {
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is(expected)).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode read(String path) throws Exception {
        return json.readTree(raw(path));
    }

    private String raw(String path) throws Exception {
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path))
                .andExpect(status().isOk()).andReturn();
        result.getResponse().setCharacterEncoding("UTF-8");
        return result.getResponse().getContentAsString();
    }
}
