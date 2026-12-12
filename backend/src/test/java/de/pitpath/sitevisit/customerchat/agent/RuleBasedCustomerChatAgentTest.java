package de.pitpath.sitevisit.customerchat.agent;

import de.pitpath.sitevisit.customerchat.MessageComposer;
import de.pitpath.sitevisit.customerchat.TopicState;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.*;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RuleBasedCustomerChatAgentTest {
    private final RuleBasedCustomerChatAgent agent = new RuleBasedCustomerChatAgent();

    private static TopicState topic(String id, String label, boolean photo, String question) {
        return new TopicState(id, label, question, photo, TopicState.Status.ASKED, null, null, List.of(), null);
    }

    private static final List<TopicState> TOPICS = List.of(
            topic("dob", "Date of birth", false, "Könnten Sie mir für die Netzanmeldung noch Ihr Geburtsdatum mitteilen?"),
            topic("meter", "Meter number", false, "Könnten Sie mir Ihre Stromzählernummer schicken?"),
            topic("timing", "Preferred timing", false, "Wann würde Ihnen die Installation am besten passen?"),
            topic("photo", "Existing heating system photos", true, "Haben Sie Fotos Ihrer Heizung, die Sie mir schicken könnten?"));

    private Map<String, TopicUpdate> run(String text, PhotoInfo... photos) {
        AgentTurn turn = agent.interpret(new AgentInput(true, TOPICS, List.of(new InboundPiece(text, List.of(photos))), 0, 2));
        return turn.updates().stream().collect(Collectors.toMap(TopicUpdate::topicId, u -> u));
    }

    @Test
    void mapsFreeTextClausesToTopicsWithVerbatimQuotes() {
        String text = "Hallo! Ich bin am 03.04.1978 geboren und die Zählernummer ist 1EMH0012345678. Am liebsten im Frühjahr.";
        var updates = run(text);
        assertThat(updates).containsOnlyKeys("dob", "meter", "timing");
        updates.values().forEach(u -> assertThat(text).contains(u.quote()));
        assertThat(updates.get("dob").quote()).contains("03.04.1978");
        assertThat(updates.get("meter").quote()).contains("1EMH0012345678");
        assertThat(updates.get("timing").quote()).isEqualTo("Am liebsten im Frühjahr.");
    }

    @Test
    void numberedRepliesFollowTheQuestionOrder() {
        String text = "1) 12.5.1980\n2) 1APX99887766\n3) Sommer 2027";
        var updates = run(text);
        assertThat(updates.get("dob").answer()).isEqualTo("12.5.1980");
        assertThat(updates.get("meter").answer()).isEqualTo("1APX99887766");
        assertThat(updates.get("timing").answer()).isEqualTo("Sommer 2027");
    }

    @Test
    void darkPhotosAreUnclearAndAskedAgainBriefly() {
        var turn = agent.interpret(new AgentInput(true, TOPICS, List.of(new InboundPiece("Hier die Heizung",
                List.of(new PhotoInfo("whatsapp-1.jpg", true, false)))), 0, 2));
        TopicUpdate photo = turn.updates().stream().filter(u -> u.topicId().equals("photo")).findFirst().orElseThrow();
        assertThat(photo.status()).isEqualTo("unclear");
        assertThat(photo.reason()).isEqualTo("Photo too dark to read");
        Ask ask = turn.asks().stream().filter(a -> a.topicId().equals("photo")).findFirst().orElseThrow();
        assertThat(ask.question()).isEqualTo("Das Foto von der Heizung ist leider zu dunkel. Könnten Sie es bei mehr Licht noch einmal schicken?");
        assertThat(turn.asks()).extracting(Ask::topicId).containsExactly("dob", "meter", "timing", "photo");
        turn.asks().forEach(a -> assertThat(MessageComposer.safeQuestion(a.question())).as(a.question()).isTrue());
    }

    @Test
    void greetingsAndUnrelatedTextAreNotAnswers() {
        assertThat(run("Hallo, danke!")).isEmpty();
        var only = agent.interpret(new AgentInput(true, List.of(TOPICS.get(1)), List.of(new InboundPiece("Mache ich morgen", List.of())), 0, 2));
        assertThat(only.updates()).isEmpty();
    }

    @Test
    void guardRejectsPricesAdviceLinksAndInternalWording() {
        assertThat(MessageComposer.safeQuestion("Wann passt Ihnen die Installation?")).isTrue();
        assertThat(MessageComposer.safeQuestion("Das kostet 500 €, passt das?")).isFalse();
        assertThat(MessageComposer.safeQuestion("Ich empfehle eine Wärmepumpe, oder?")).isFalse();
        assertThat(MessageComposer.safeQuestion("Schauen Sie auf https://example.com?")).isFalse();
        assertThat(MessageComposer.safeQuestion("Laut interner Notiz fehlt der Zählerschrank?")).isFalse();
        assertThat(MessageComposer.safeQuestion("Wie viel Förderung möchten Sie?")).isFalse();
        assertThat(MessageComposer.safeQuestion("Bitte schicken Sie das Foto.")).isFalse();
        // Formal address throughout: never a first name together with "Sie".
        assertThat(MessageComposer.first("Anna Schneider", List.of(), "HEAT_PUMP", true)).startsWith("Guten Tag, vielen Dank")
                .doesNotContain("Anna");
        assertThat(MessageComposer.first("Frau Anna Schneider", List.of(), "HEAT_PUMP", true))
                .startsWith("Guten Tag Frau Schneider, vielen Dank").doesNotContain("Anna");
    }
}
