package de.pitpath.sitevisit.customerchat.agent;

import de.pitpath.sitevisit.customerchat.TopicState;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Deterministic agent: keyword and pattern matching. Used when no model service is configured,
 * when the model call fails, and for repeatable demos. It is conservative: a clause that
 * matches no topic is ignored rather than guessed.
 */
@Component
public class RuleBasedCustomerChatAgent implements CustomerChatAgent {

    // Sentence ends need trailing space, so dates and "1.8.0" stay whole. Every clause is a verbatim substring.
    private static final Pattern SPLIT = Pattern.compile("(?<=[.!?;])\\s+|\\s+(?:und|and|außerdem|also)\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBERED = Pattern.compile("^\\s*(\\d)\\s*[).:-]\\s*");
    private static final Pattern FILLER = Pattern.compile(
            "(?i)^(hallo|hello|hi|hey|good (morning|afternoon|evening)|guten (tag|morgen|abend)|moin|servus|danke( schön| sehr)?|vielen dank|thanks?( you)?|lg|viele grüße|gruß|grüße|best|cheers|anbei|hier|here)\\b[\\s,.!]*([a-zäöüß]+[\\s,.!]*)?$");

    @Override
    public String name() {
        return "rules";
    }

    @Override
    public AgentTurn interpret(AgentInput input) {
        List<TopicState> open = input.topics().stream().filter(TopicState::open).toList();
        Map<String, TopicUpdate> updates = new LinkedHashMap<>();

        for (InboundPiece piece : input.pieces()) {
            String text = piece.text() == null ? "" : piece.text();
            List<Span> clauses = clauses(text);
            List<Span> leftovers = new ArrayList<>();
            for (Span clause : clauses) {
                TopicState target = numbered(clause, input.topics(), open, updates);
                if (target == null) target = best(clause.text(), open, updates, false);
                if (target == null) {
                    leftovers.add(clause);
                    continue;
                }
                String answer = NUMBERED.matcher(clause.text()).replaceFirst("").strip();
                if (answer.isEmpty()) answer = clause.text();
                updates.put(target.id(), new TopicUpdate(target.id(), "answered", answer, answer, List.of(), null));
            }
            // One open question left and an unmatched answer: that answer is for it.
            List<TopicState> openText = open.stream().filter(t -> !t.photo() && !updates.containsKey(t.id())).toList();
            List<Span> useful = leftovers.stream().filter(s -> !FILLER.matcher(s.text()).matches()).toList();
            if (openText.size() == 1 && useful.size() == 1 && TopicHints.plausible(openText.getFirst(), useful.getFirst().text())) {
                TopicState only = openText.getFirst();
                Span s = useful.getFirst();
                updates.put(only.id(), new TopicUpdate(only.id(), "answered", s.text(), s.text(), List.of(), null));
            }
            for (PhotoInfo photo : piece.photos()) {
                TopicState target = photoTarget(text, open, updates);
                if (target == null) continue;
                TopicUpdate previous = updates.get(target.id());
                List<String> files = new ArrayList<>(previous == null ? List.of() : previous.photos());
                files.add(photo.filename());
                String quote = previous != null ? previous.quote() : null;
                if (photo.unusable()) {
                    String reason = photo.dark() ? "Photo too dark to read" : "Photo too blurry to read";
                    updates.put(target.id(), new TopicUpdate(target.id(), "unclear", null, quote, files, reason));
                } else {
                    updates.put(target.id(), new TopicUpdate(target.id(), "answered", "Photo " + photo.filename(), quote, files, null));
                }
            }
        }

        List<Ask> asks = new ArrayList<>();
        for (TopicState topic : open) {
            TopicUpdate update = updates.get(topic.id());
            if (update != null && "answered".equals(update.status())) continue;
            String reason = update != null ? update.reason() : topic.reason();
            asks.add(new Ask(topic.id(), askFor(topic, reason, input.german())));
        }
        return new AgentTurn(List.copyOf(updates.values()), asks);
    }

    /** The default follow-up wording for a topic. Also the guard's fallback. */
    public static String askFor(TopicState topic, String reason, boolean de) {
        if (topic.photo() && reason != null && reason.startsWith("Photo too")) {
            boolean dark = reason.contains("dark");
            String noun = TopicHints.photoNoun(topic, de);
            return de
                    ? "Das Foto" + noun + " ist leider " + (dark ? "zu dunkel" : "unscharf") + ". Könnten Sie es "
                    + (dark ? "bei mehr Licht" : "ruhig gehalten") + " noch einmal schicken?"
                    : "The photo" + noun + " is a bit too " + (dark ? "dark" : "blurry") + " to read. Could you send it again "
                    + (dark ? "with more light" : "holding the phone steady") + "?";
        }
        return topic.question();
    }

    record Span(String text) {}

    private static List<Span> clauses(String text) {
        List<Span> out = new ArrayList<>();
        for (String line : text.split("\\R")) {
            for (String part : SPLIT.split(line)) {
                String s = part.strip();
                if (s.length() > 1) out.add(new Span(s));
            }
        }
        return out;
    }

    private static TopicState numbered(Span clause, List<TopicState> all, List<TopicState> open, Map<String, TopicUpdate> done) {
        Matcher m = NUMBERED.matcher(clause.text());
        if (!m.find()) return null;
        int n = Integer.parseInt(m.group(1));
        if (n < 1 || n > all.size()) return null;
        TopicState topic = all.get(n - 1);
        return open.contains(topic) && !topic.photo() && !done.containsKey(topic.id()) ? topic : null;
    }

    private static TopicState best(String text, List<TopicState> open, Map<String, TopicUpdate> done, boolean photos) {
        TopicState best = null;
        int bestScore = 0;
        for (TopicState topic : open) {
            if (topic.photo() != photos || done.containsKey(topic.id())) continue;
            int score = TopicHints.score(topic, text);
            if (score > bestScore) {
                best = topic;
                bestScore = score;
            }
        }
        return best;
    }

    private static TopicState photoTarget(String text, List<TopicState> open, Map<String, TopicUpdate> done) {
        List<TopicState> photoTopics = open.stream().filter(TopicState::photo).toList();
        if (photoTopics.isEmpty()) return null;
        TopicState byText = best(text, photoTopics, Map.of(), true);
        if (byText != null) return byText;
        return photoTopics.stream().filter(t -> !done.containsKey(t.id())).findFirst().orElse(photoTopics.getFirst());
    }
}
