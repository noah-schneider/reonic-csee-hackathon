package de.pitpath.sitevisit.customerchat.agent;

import de.pitpath.sitevisit.customerchat.TopicState;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Keywords and photo wording per customer topic label (see WhatsAppQuestions). */
final class TopicHints {
    private TopicHints() {}

    record Hint(List<String> keywords, Pattern pattern, String photoDe, String photoEn) {}

    private static Hint words(String... keywords) {
        return new Hint(List.of(keywords), null, null, null);
    }

    private static final Map<String, Hint> HINTS = Map.ofEntries(
            Map.entry("Date of birth", new Hint(List.of("geburt", "geboren", "birth", "born"),
                    Pattern.compile("\\b\\d{1,2}\\.\\s?\\d{1,2}\\.\\s?(19|20)\\d{2}\\b|\\b(19|20)\\d{2}-\\d{2}-\\d{2}\\b"), null, null)),
            Map.entry("Meter number", new Hint(List.of("zählernummer", "zaehlernummer", "zähler-nr", "zählernr", "meter number", "meter no", "nummer"),
                    Pattern.compile("\\b(?=[0-9A-Z]*\\d)(?=[0-9A-Z]*[A-Z0-9]{8})[0-9A-Z]{8,}\\b"), null, null)),
            Map.entry("Power of attorney", new Hint(List.of("vollmacht", "attorney", "unterschrieben", "signed"), null,
                    "der Vollmacht", "of the power of attorney")),
            Map.entry("Preferred timing", words("frühjahr", "fruehjahr", "frühling", "sommer", "herbst", "winter", "januar", "februar",
                    "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember",
                    "spring", "summer", "autumn", "fall", "asap", "so schnell", "sobald", "möglichst bald", "nächstes jahr",
                    "next year", "this year", "dieses jahr", "monat", "month", "woche", "week", "installation", "starten", "start")),
            Map.entry("Meter location", words("keller", "flur", "hauswirtschaft", "hwr", "garage", "abstellraum", "treppenhaus",
                    "basement", "cellar", "hallway", "utility room", "zählerschrank", "zähler ist", "zähler hängt", "meter is")),
            Map.entry("Meter reading 1.8.0", new Hint(List.of("1.8.0", "zähler", "zaehler", "meter", "zählerstand"), null,
                    "vom Zähler", "of the meter")),
            Map.entry("Meter reading 2.8.0", new Hint(List.of("2.8.0", "einspeis", "feed-in"), null,
                    "vom Zählerstand 2.8.0", "of the 2.8.0 reading")),
            Map.entry("Existing roof photos", new Hint(List.of("dach", "roof", "ziegel"), null, "vom Dach", "of the roof")),
            Map.entry("Existing heating system photos", new Hint(List.of("heizung", "kessel", "therme", "heating", "boiler", "furnace"),
                    null, "von der Heizung", "of the heating")),
            Map.entry("Property ownership", words("eigentümer", "eigentuemer", "gehört", "eigentum", "wohnen", "wohne", "miete",
                    "owner", "own it", "we own", "i own", "live there", "rent")),
            Map.entry("Property type", words("einfamilienhaus", "doppelhaus", "doppelhaushälfte", "reihenhaus", "mehrfamilienhaus",
                    "bungalow", "wohnung", "detached", "semi", "terraced", "apartment", "flat", "house")),
            Map.entry("Hot water supply", words("warmwasser", "durchlauferhitzer", "boiler", "speicher", "hot water", "water heater")),
            Map.entry("Solar thermal", words("solarthermie", "solar thermal", "thermische")),
            Map.entry("Existing solar installation", words("pv", "photovoltaik", "balkonkraftwerk", "solaranlage", "solarmodul",
                    "solar panel", "balcony")),
            Map.entry("Listed building", words("denkmal", "listed", "heritage")),
            Map.entry("Solar system size", words("kwp", "kw", "module", "größe", "groesse", "size", "panels")),
            Map.entry("Other requests", words("wunsch", "wünsche", "wallbox", "batterie", "speicher", "notstrom", "wish",
                    "battery", "charger", "sonst", "else", "außerdem", "also"))
    );

    static Hint of(TopicState topic) {
        return HINTS.getOrDefault(topic.label(), words(topic.label().toLowerCase(Locale.ROOT)));
    }

    /** Keyword hits plus a strong bonus for a matching pattern. */
    static int score(TopicState topic, String text) {
        Hint hint = of(topic);
        String t = text.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String k : hint.keywords()) if (t.contains(k)) score += k.length() > 4 ? 2 : 1;
        if (hint.pattern() != null && hint.pattern().matcher(text).find()) score += 3;
        return score;
    }

    /** A topic with a known answer shape (a date, a meter number) only accepts text of that shape. */
    static boolean plausible(TopicState topic, String text) {
        Hint hint = of(topic);
        return hint.pattern() == null || hint.pattern().matcher(text).find();
    }

    static String photoNoun(TopicState topic, boolean de) {
        Hint hint = of(topic);
        String noun = de ? hint.photoDe() : hint.photoEn();
        return noun == null ? "" : " " + noun;
    }
}
