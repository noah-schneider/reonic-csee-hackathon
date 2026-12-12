package de.pitpath.sitevisit.customerchat;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Every customer-facing text is assembled here from fixed wording plus per-topic questions.
 * {@link #safeQuestion} is the guard for agent-written questions.
 */
public final class MessageComposer {
    private MessageComposer() {}

    private static final Pattern FORBIDDEN = Pattern.compile(
            "€|\\beur\\b|euro|preis|price|kosten|cost|angebot|offer|rabatt|discount|förder|foerder|grant|subsid|zuschuss|kfw"
                    + "|empfehl|recommend|advice|ratschlag|sollten sie|you should|http|www\\.|@|checkliste?|checklist|needs_human"
                    + "|intern|notiz|\\bnote\\b|\\bstatus\\b|prompt|assistant:|system:",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> TITLES = Set.of("familie", "family", "herr", "frau", "mr", "mrs", "ms", "dr", "dr.");

    /** Agent questions must be short, a question, and free of prices, advice, links and internal wording. */
    public static boolean safeQuestion(String text) {
        if (text == null) return false;
        String t = text.strip();
        return !t.isEmpty() && t.length() <= 300 && t.contains("?") && !t.contains("\n") && !FORBIDDEN.matcher(t).find();
    }

    public static String greetingName(String customerName) {
        if (customerName == null || customerName.isBlank()) return null;
        String[] parts = customerName.strip().split("\\s+");
        return TITLES.contains(parts[0].toLowerCase(Locale.ROOT)) ? customerName.strip() : parts[0];
    }

    public static String first(String customerName, List<TopicState> topics, String fundingMode, boolean de) {
        String name = greetingName(customerName);
        StringBuilder out = new StringBuilder(de ? "Hallo" : "Hi");
        if (name != null) out.append(' ').append(name);
        out.append(de ? ", vielen Dank für den Termin!" : ", thanks for the visit!");
        boolean heatPumpFunding = "HEAT_PUMP".equals(fundingMode);
        if (topics.isEmpty()) {
            out.append(de ? " Wir würden gern kurz prüfen, mit welcher Förderung Sie für Ihre Wärmepumpe rechnen können."
                    : " We'd like to quickly check how much funding you can expect for your heat pump.");
            return out.toString();
        }
        if (topics.size() == 1) {
            out.append(de ? " Für die Planung fehlt uns noch eine Angabe:\n\n" : " We still need one detail for the planning:\n\n")
                    .append(topics.getFirst().question());
        } else {
            out.append(de ? " Für die Planung fehlen uns noch ein paar Angaben:\n" : " We still need a few details for the planning:\n");
            for (int i = 0; i < topics.size(); i++) out.append('\n').append(i + 1).append(". ").append(topics.get(i).question());
        }
        if (heatPumpFunding) {
            out.append(de ? "\n\nZum Schluss stelle ich Ihnen noch ein paar kurze Fragen zur KfW-Förderung Ihrer Wärmepumpe."
                    : "\n\nAt the end, I'll ask a few short questions about KfW funding for your heat pump.");
        }
        out.append(de
                ? "\n\nAntworten Sie einfach hier, gern auch mit Fotos und in mehreren Nachrichten. Unser digitaler Assistent fragt kurz nach, falls etwas fehlt."
                : "\n\nJust reply here, with photos too, in as many messages as you like. Our digital assistant will follow up briefly if anything is missing.");
        return out.toString();
    }

    public static String followUp(List<String> asks, boolean de, boolean lastRound) {
        if (asks.size() == 1) {
            return (de ? (lastRound ? "Danke! Zum Schluss noch eine Sache:\n\n" : "Danke! Eine Sache fehlt uns noch:\n\n")
                    : (lastRound ? "Thanks! One last thing:\n\n" : "Thanks! One more thing:\n\n")) + asks.getFirst();
        }
        StringBuilder out = new StringBuilder(de
                ? "Danke! " + count(asks.size(), true) + " Punkte fehlen uns noch:\n"
                : "Thanks! " + count(asks.size(), false) + " things are still missing:\n");
        for (int i = 0; i < asks.size(); i++) out.append('\n').append(i + 1).append(". ").append(asks.get(i));
        return out.toString();
    }

    public static String thanks(boolean de, boolean complete, boolean fundingFollows) {
        if (fundingFollows) {
            return complete
                    ? (de ? "Vielen Dank, damit haben wir alle Angaben für die Planung!" : "Thank you, that's everything we need for the planning!")
                    : (de ? "Vielen Dank für Ihre Antworten! Den Rest klären wir beim nächsten Kontakt." : "Thanks for your answers! We'll sort out the rest next time we talk.");
        }
        return complete
                ? (de ? "Vielen Dank, damit haben wir alles, was wir brauchen! Ihr Berater meldet sich bei Ihnen."
                : "Thank you, that's everything we need! Your advisor will be in touch.")
                : (de ? "Vielen Dank für Ihre Antworten! Den Rest klären wir beim nächsten Kontakt. Ihr Berater meldet sich bei Ihnen."
                : "Thanks for your answers! We'll sort out the rest next time we talk. Your advisor will be in touch.");
    }

    public static String fundingThanks(boolean de) {
        return de ? "Vielen Dank für Ihre Antworten! Ihr Berater meldet sich bei Ihnen." : "Thank you for your answers! Your advisor will be in touch.";
    }

    public static String fundingDeclined(boolean de) {
        return de ? "Kein Problem, dann lassen wir die Förderfragen weg. Ihr Berater meldet sich bei Ihnen."
                : "No problem, we'll skip the funding questions. Your advisor will be in touch.";
    }

    public static String fundingIncomplete(boolean de) {
        return de ? "Kein Problem, die Förderung klären wir dann persönlich. Ihr Berater meldet sich bei Ihnen."
                : "No problem, we'll go through the funding in person. Your advisor will be in touch.";
    }

    private static String count(int n, boolean de) {
        String[] german = {"Null", "Eine", "Zwei", "Drei", "Vier", "Fünf"};
        String[] english = {"Zero", "One", "Two", "Three", "Four", "Five"};
        return n < german.length ? (de ? german[n] : english[n]) : String.valueOf(n);
    }
}
