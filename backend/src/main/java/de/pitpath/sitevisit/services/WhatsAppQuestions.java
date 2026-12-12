package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.annotation.JsonIgnore;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.Trade;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Only ask about details the customer can reasonably supply. Never include internal notes. */
@Component
@RequiredArgsConstructor
public class WhatsAppQuestions {
    private final ChecklistEngine engine;

    public record Question(String id, String label, @JsonIgnore String english, @JsonIgnore String german) {
        public String text(boolean de) { return de ? german : english; }
        public boolean concernsAuthorization() { return label.startsWith("Power of attorney"); }
    }

    /** These links are for the installer. Their labels and IDs never become questions. */
    public record SiteCheck(String id, String label) {}

    public record Options(List<Question> questions, List<SiteCheck> siteChecks) {
        public List<Question> select(List<String> itemIds, boolean requestVisitTime) {
            List<String> ids = itemIds == null ? List.of() : itemIds;
            int count = ids.size() + (requestVisitTime ? 1 : 0);
            if (count < 1 || count > 5) throw new BadRequestException("Select one to five questions");
            var selected = new ArrayList<Question>();
            for (var question : questions) {
                if (ids.contains(question.id())) selected.add(question);
            }
            if (selected.size() != ids.size() || (requestVisitTime && siteChecks.isEmpty())) {
                throw new ConflictException("The selected questions have changed. Check your selection and try again.");
            }
            if (requestVisitTime) selected.add(VISIT_TIME);
            return selected;
        }
    }

    private static final Question VISIT_TIME = new Question("visit-time", "Specialist visit time",
            "When would be a good time for a specialist to visit and check the remaining details on site?",
            "Wann würde es Ihnen für einen Vor-Ort-Termin mit einer Fachkraft passen?");

    // Missing paperwork, general notes and office decisions do not by themselves imply another visit.
    private static String siteCheck(String title) {
        return switch (title) {
            case "Can scaffolding be put up?" -> "Scaffolding feasibility";
            case "Scaffolding area" -> "Scaffolding access";
            case "Roof pitch", "Tile type", "Meter cabinet number", "Wall penetration, inside", "Wall penetration, outside" -> title;
            case "Photo of a roof tile" -> "Roof tile close-up";
            case "Photos of the meter cabinet" -> "Meter cabinet interior";
            case "Meter cabinet replacement" -> "Cabinet replacement assessment";
            case "What are the dimensions of the narrowest and lowest passage on the way to the room where the new heat pump's indoor unit will stand?" -> "Access measurements";
            case "Location of the new heat pump's indoor unit" -> "Indoor unit location";
            case "Heat pump location outdoors" -> "Outdoor unit location";
            case "How far is the heat pump's location from neighbouring buildings?" -> "Clearance to neighbouring buildings";
            case "Connection to the control box" -> "Control box connection";
            case "Meters need merging?" -> "Meter consolidation";
            case "Meter change needed?" -> "Meter replacement assessment";
            case "Photo of the service connection box" -> "Service connection box";
            case null, default -> null;
        };
    }

    private record Topic(String title, String label, String en, String de) {}

    private static final List<Topic> TOPICS = List.of(
            new Topic("Customer's date of birth", "Date of birth",
                    "Could you let me know your date of birth for the grid registration?",
                    "Könnten Sie mir für die Netzanmeldung noch Ihr Geburtsdatum mitteilen?"),
            new Topic("Meter number", "Meter number",
                    "Could you send me your electricity meter number?",
                    "Könnten Sie mir Ihre Stromzählernummer schicken?"),
            new Topic("Photo or file of the power of attorney", "Power of attorney · check status",
                    "Have you already signed the power of attorney, or should we send it to you to sign?",
                    "Haben Sie die Vollmacht bereits unterschrieben oder dürfen wir sie Ihnen zur Unterschrift zusenden?"),
            new Topic("When should the project be carried out?", "Preferred timing",
                    "When would you like the installation to take place?",
                    "Wann würde Ihnen die Installation am besten passen?"),
            new Topic("Meter location", "Meter location",
                    "Where is the electricity meter located?", "Wo befindet sich Ihr Stromzähler?"),
            new Topic("Photo of meter 1.8.0 (readable meter number and reading)", "Meter reading 1.8.0",
                    "Do you have a photo showing the meter number and the 1.8.0 reading?",
                    "Haben Sie ein Foto, auf dem Zählernummer und Zählerstand 1.8.0 zu sehen sind?"),
            new Topic("Photo of meter 2.8.0 (readable meter number and reading)", "Meter reading 2.8.0",
                    "Do you have a photo showing the meter number and the 2.8.0 reading?",
                    "Haben Sie ein Foto, auf dem Zählernummer und Zählerstand 2.8.0 zu sehen sind?"),
            new Topic("Photos of the roof surfaces", "Existing roof photos",
                    "Do you have any photos of the roof you could share?",
                    "Haben Sie Fotos der Dachflächen, die Sie mir schicken könnten?"),
            new Topic("Photos of the current heating system", "Existing heating system photos",
                    "Do you have any photos of your heating system you could share?",
                    "Haben Sie Fotos Ihrer Heizung, die Sie mir schicken könnten?"),
            new Topic("Ownership", "Property ownership",
                    "Do you own the property, and do you live there?",
                    "Gehört Ihnen die Immobilie und wohnen Sie selbst dort?"),
            new Topic("Property type", "Property type",
                    "What type of building is the installation for?",
                    "Um welche Art von Gebäude handelt es sich?"),
            new Topic("How is hot water supplied?", "Hot water supply",
                    "How is your hot water heated at the moment?", "Wie wird bei Ihnen aktuell das Warmwasser erwärmt?"),
            new Topic("Is there a solar thermal system?", "Solar thermal",
                    "Do you have a solar thermal system?", "Haben Sie eine Solarthermieanlage?"),
            new Topic("Existing PV system (incl. balcony solar)", "Existing solar installation",
                    "Do you already have solar panels, including any balcony panels?",
                    "Haben Sie bereits eine PV-Anlage oder ein Balkonkraftwerk?"),
            new Topic("Is the building listed (heritage protection)?", "Listed building",
                    "Is your building listed for heritage protection?", "Steht Ihr Gebäude unter Denkmalschutz?"),
            new Topic("Desired system size in kWp", "Solar system size",
                    "What size solar installation did you have in mind?", "Welche Größe wünschen Sie sich für Ihre PV-Anlage?"),
            new Topic("Other customer wishes", "Other requests",
                    "Is there anything else you’d like us to consider?", "Haben Sie noch weitere Wünsche für die Planung?"));

    public Options available(Checklist checklist, FilledChecklist filled) {
        return available(checklist, filled, List.of());
    }

    // Resolve the intent locally. The text service must never see the source
    // material, and absence of an attachment is not evidence of a signature.
    private static final Pattern UNSIGNED = Pattern.compile(
            "\\b(?:nicht|nie|keine?|not|never|yet to|haven['’]t|hasn['’]t|didn['’]t)\\b.{0,50}\\b(?:unterschr\\w*|unterzeich\\w*|sign(?:ed)?)\\b"
            + "|\\b(?:unsigned|unsigniert|unterschrift fehlt|noch zu unterschreiben|signature pending)\\b");
    private static final Pattern SIGNED = Pattern.compile(
            "\\b(?:bereits|schon|wurde|habe ich|ist) (?:unterschrieben|unterzeichnet)\\b"
            + "|\\b(?:already|have|has been|was|is) signed\\b");

    private static Topic authorization(Topic fallback, FilledChecklist filled, List<String> transcript) {
        var statements = Stream.concat(transcript.stream(),
                Stream.concat(filled.flags() == null ? Stream.empty() : filled.flags().stream().map(f -> f.text()),
                        filled.items().values().stream().map(a -> a.note())))
                .filter(Objects::nonNull).flatMap(line -> Stream.of(line.split("(?<=[.!?])|\\n")))
                .filter(line -> !line.stripTrailing().endsWith("?"))
                .map(line -> line.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "))
                .filter(line -> line.contains("vollmacht") || line.contains("power of attorney"))
                .toList();
        boolean absent = statements.stream().anyMatch(line -> UNSIGNED.matcher(line).find());
        boolean present = statements.stream().anyMatch(line -> !UNSIGNED.matcher(line).find() && SIGNED.matcher(line).find());
        if (absent == present) return fallback;
        if (absent) return new Topic(fallback.title(), "Power of attorney · offer to send",
                "May we send you the power of attorney to sign?",
                "Dürfen wir Ihnen die Vollmacht zur Unterschrift zusenden?");
        return new Topic(fallback.title(), "Power of attorney · request copy",
                "Could you send me a copy of the signed power of attorney?",
                "Könnten Sie mir eine Kopie der unterschriebenen Vollmacht schicken?");
    }

    public Options available(Checklist checklist, FilledChecklist filled, List<String> transcript) {
        var hidden = engine.hiddenItemIds(checklist, filled);
        var items = engine.indexAllItems(checklist).stream()
                .filter(i -> i.item().isFillable() && !hidden.contains(i.item().id())).toList();
        var result = new ArrayList<Question>();
        for (Topic topic : TOPICS) {
            var fields = items.stream().filter(i -> topic.title().equals(i.item().title()))
                    .map(i -> i.item().id()).toList();
            // The same birth date can appear in both trades. Ask once, and never ask again if known.
            if (fields.stream().anyMatch(id -> filled.items().containsKey(id)
                    && filled.items().get(id).status() == FillStatus.FILLED)) continue;
            Topic intent = topic.title().equals("Photo or file of the power of attorney")
                    ? authorization(topic, filled, transcript) : topic;
            fields.stream().filter(id -> !filled.items().containsKey(id)
                    || filled.items().get(id).status() != FillStatus.NOT_APPLICABLE).findFirst()
                    .ifPresent(id -> result.add(new Question(id, intent.label(), intent.en(), intent.de())));
        }
        var checks = new ArrayList<SiteCheck>();
        for (var index : items) {
            var item = index.item();
            var answer = filled.items().get(item.id());
            if (answer != null && (answer.status() == FillStatus.FILLED || answer.status() == FillStatus.NOT_APPLICABLE)) continue;
            String label = siteCheck(item.title());
            if (label == null) continue;
            if ("Connection to the control box".equals(item.title())) {
                label += Trade.from(index.segmentName()) == Trade.HEAT_PUMP ? " (heat pump)" : " (solar)";
            }
            checks.add(new SiteCheck(item.id(), label));
        }
        return new Options(result, checks);
    }

    public static String compose(String customer, String language, List<Question> questions) {
        boolean de = "de".equals(language);
        String greeting = de ? "Hallo" : "Hi";
        if (customer != null && !customer.isBlank()) greeting += " " + customer.strip().split("\\s+")[0];
        String body = questions.size() == 1 ? questions.getFirst().text(de)
                : (de ? "Ich habe noch ein paar Fragen zu unserem Termin:" : "A few quick questions after our visit:")
                + questions.stream().map(q -> "\n• " + q.text(de)).collect(Collectors.joining());
        return greeting + "! " + body + (de ? "\n\nVielen Dank!" : "\n\nThanks!");
    }
}
