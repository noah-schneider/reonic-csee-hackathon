package de.pitpath.sitevisit.customerchat.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.JsonSchemaBuilder;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.customerchat.TopicState;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import java.util.*;
import org.springframework.stereotype.Component;

import static de.pitpath.sitevisit.ai.JsonSchemaBuilder.*;

/**
 * Model-backed agent. It sees only the selected topics (label and question), their current
 * answers and the customer's new messages. Never visit notes, checklist values or funding replies.
 */
@Component
public class OpenAiCustomerChatAgent implements CustomerChatAgent {

    private static final String SYSTEM = """
            You help an installer's office read a homeowner's WhatsApp replies after a solar / heat pump site visit.
            You get the open topics (id, label, the question we asked, whether a photo is expected, the current answer)
            and the customer's new messages (text and attached photo filenames with quality flags).

            For every topic the new messages answer, return an update:
            - status "answered" when the answer is clear; "unclear" when it is vague, contradictory, or the photo is unusable.
            - answer: the answer in a few words, in the customer's language. null for a photo-only answer.
            - quote: an EXACT, verbatim substring of one customer message that supports the answer (copy characters exactly).
              null if the answer is only a photo.
            - photos: attached filenames that belong to this topic. A photo flagged dark or blurry makes the topic "unclear".
            - reason: for "unclear", a short English reason for the installer (e.g. "Photo too dark to read"). Otherwise null.
            Only use topic ids from the list. Do not update a topic the messages do not address. Never guess.

            Then, for every topic that is still not answered after this update, write ONE short follow-up question
            (max 25 words) in the requested language, polite form ("Sie" in German). Ask only about that topic.
            Never mention prices, costs, offers, funding, recommendations, technical advice, other topics, or internal notes.
            """;

    private final OpenAiClient client;
    private final OpenAiProperties properties;
    private final PipelineTracer tracer;
    private final ObjectMapper json = new ObjectMapper();

    public OpenAiCustomerChatAgent(OpenAiClient client, OpenAiProperties properties, PipelineTracer tracer) {
        this.client = client;
        this.properties = properties;
        this.tracer = tracer;
    }

    @Override
    public String name() {
        return "openai";
    }

    public boolean available() {
        return client.isConfigured();
    }

    @Override
    public AgentTurn interpret(AgentInput input) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("language", input.german() ? "German" : "English");
        user.put("followUpRound", input.followUpRound());
        user.put("maxFollowUpRounds", input.maxRounds());
        user.put("openTopics", input.topics().stream().filter(TopicState::open).map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.id());
            m.put("label", t.label());
            m.put("question", t.question());
            m.put("expectsPhoto", t.photo());
            m.put("currentStatus", t.status().name().toLowerCase(Locale.ROOT));
            m.put("currentAnswer", t.answer());
            m.put("currentReason", t.reason());
            return m;
        }).toList());
        user.put("newMessages", input.pieces().stream().map(p -> Map.of(
                "text", p.text() == null ? "" : p.text(),
                "photos", p.photos().stream().map(ph -> Map.of("filename", ph.filename(), "dark", ph.dark(), "blurry", ph.blurry())).toList()
        )).toList());

        Map<String, Object> schema = obj()
                .prop("updates", array(obj()
                        .prop("topicId", str())
                        .prop("status", strEnum("answered", "unclear"))
                        .prop("answer", nullableStr())
                        .prop("quote", nullableStr())
                        .prop("photos", array(str()))
                        .prop("reason", nullableStr())
                        .build()))
                .prop("asks", array(obj().prop("topicId", str()).prop("question", str()).build()))
                .build();
        TraceContext trace = tracer.startTrace("customer-whatsapp-agent", null, List.of("customer-chat"), Map.of(), Map.of());
        try {
            JsonNode out = client.chatJson(properties.textModel(), SYSTEM, json.writeValueAsString(user),
                    "customer_chat_turn", schema, "low", trace, "customer-chat-turn", null);
            List<TopicUpdate> updates = new ArrayList<>();
            for (JsonNode u : out.path("updates")) {
                List<String> photos = new ArrayList<>();
                u.path("photos").forEach(p -> photos.add(p.asText()));
                updates.add(new TopicUpdate(u.path("topicId").asText(), u.path("status").asText(),
                        text(u, "answer"), text(u, "quote"), photos, text(u, "reason")));
            }
            List<Ask> asks = new ArrayList<>();
            for (JsonNode a : out.path("asks")) asks.add(new Ask(a.path("topicId").asText(), a.path("question").asText()));
            tracer.finishTrace(trace, Map.of("updates", updates.size(), "asks", asks.size()), Map.of());
            return new AgentTurn(updates, asks);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            tracer.finishTrace(trace, Map.of("error", "serialization"), Map.of());
            throw new IllegalStateException("Could not prepare the customer chat request", e);
        } catch (RuntimeException e) {
            tracer.finishTrace(trace, Map.of("error", e.getClass().getSimpleName()), Map.of());
            throw e;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() || v.asText().isBlank() ? null : v.asText();
    }
}
