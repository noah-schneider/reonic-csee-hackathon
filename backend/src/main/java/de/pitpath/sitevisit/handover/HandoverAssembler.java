package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistFlag;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.IndexedItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.Task;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.handover.HandoverModels.*;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.services.WhatsAppQuestions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Builds the planner handover from a visit's checklist, photos and transcript. Never invents values. */
public final class HandoverAssembler {

    static final int MAX_PHOTOS = 6;
    static final int MAX_PROMISES = 8;

    /** Curated key facts. Each entry lists the same field once per trade; the first visible one wins. */
    private record FactSpec(String group, String label, List<String> ids) {}

    private static final List<FactSpec> FACTS = List.of(
            new FactSpec("Project", "PV size wish", List.of("6c27d96c-a094-4a04-a792-66b929c22029")),
            new FactSpec("Project", "Timing", List.of("9e6950c6-70b7-4121-acb7-f4a348826585")),
            new FactSpec("Project", "Energy management", List.of("b5e75f13-f2fc-4213-8877-e749616d3f8e")),
            new FactSpec("Project", "Competing offer", List.of("b9ff8b42-c19f-4c29-977e-0a5eaaf41984")),
            new FactSpec("Project", "Other wishes", List.of("3a610b58-00e9-4a9f-8250-dfde30075803")),
            new FactSpec("Building", "Property type", List.of("95a7efc3-2acd-4307-a42a-d973f618f6bc")),
            new FactSpec("Building", "Ownership", List.of("f2e029d6-2700-460b-b79b-1c1789c52e39")),
            new FactSpec("Building", "Listed building", List.of("e38f2040-5ad2-462f-8bc6-6a44b1dc9762")),
            new FactSpec("Building", "Roof pitch", List.of("faf31360-166e-49e0-b2e1-0448c2138fc5")),
            new FactSpec("Building", "Tile type", List.of("d9a11fbf-48f0-41ce-a06a-4ff3ad12a64b")),
            new FactSpec("Building", "Building notes", List.of("c492d8da-7a50-4054-b0ee-6a3420847abf")),
            new FactSpec("Electrical", "Meter number", List.of("02312763-1094-45f4-89a8-7df62a843f2e", "8d990f28-3dc4-43fc-9476-e34b06c5bb4f")),
            new FactSpec("Electrical", "Meter cabinet replacement", List.of("9e18fc3f-02f8-4064-bc94-9179ee9393de")),
            new FactSpec("Electrical", "Meter cabinet number", List.of("adf45a2f-3f33-4c4f-a737-c1ea25e40034")),
            new FactSpec("Electrical", "Meters to merge", List.of("bbb6898c-dffd-44d9-8e06-a42e5643d9de")),
            new FactSpec("Electrical", "Meter change", List.of("c72e7218-9c14-4299-84a9-f85a80aee8dc")),
            new FactSpec("Electrical", "New meter for heat pump", List.of("3f99f655-a4fe-4fc8-87d0-411c9d5083c7")),
            new FactSpec("Electrical", "§ 14a EnWG", List.of("5b22bc4f-0c46-4db2-acca-80a4c1ad48a5", "493519fa-c6eb-463f-bc3b-1585317f8716")),
            new FactSpec("Electrical", "Control box", List.of("f44ea8c2-194d-4f0a-acb8-e9c93513b6d4", "562091a5-de37-4c4a-93a9-500f85b53a52")),
            new FactSpec("Electrical", "Existing PV", List.of("0c08e347-ba0f-481b-875a-622e45450818")),
            new FactSpec("Electrical", "Existing PV details", List.of("f730f804-c238-4e42-aa2e-a58745297225")),
            new FactSpec("Heating", "Hot water", List.of("b4da743f-5a00-4b3f-b8d5-2a2760ad8a3a")),
            new FactSpec("Heating", "Solar thermal", List.of("1de0a7b5-efbc-484b-8b99-b7894753754a")),
            new FactSpec("Heating", "Hot water notes", List.of("aeea755f-d220-41f8-9175-f22d35fbc349")),
            new FactSpec("Heating", "Current heating", List.of("f2efc498-c270-4a19-8943-9f390c5c98c6")),
            new FactSpec("Heating", "Distance to neighbours", List.of("a2aa5384-bca5-49f5-8528-3055955fa440")));

    private static final List<FactSpec> ACCESS = List.of(
            new FactSpec("Access", "Narrowest passage", List.of("4de79312-09c1-4786-af04-56ff91d32a12")),
            new FactSpec("Access", "Scaffolding", List.of("bd6aa2b7-d067-4bd8-8f8b-f002d9411e13")),
            new FactSpec("Access", "Scaffolding area", List.of("b3d365c5-3e1b-44f1-a790-d3f8cb089a81")),
            new FactSpec("Access", "Meter location", List.of("28e68255-1c6f-4cec-93a1-f13444060f26", "56a5c6e3-8b48-4181-9015-1ba7b54b6282")),
            new FactSpec("Access", "Outdoor unit", List.of("ba7ef50f-a44a-41ce-8ed4-09bac0bfbce0")));

    /** Photo subjects in the order a planner looks for them. */
    private static final List<FactSpec> PHOTO_SUBJECTS = List.of(
            new FactSpec("", "Roof", List.of("1aa2942f-cf3c-4dbc-bd41-354d75390a11")),
            new FactSpec("", "Meter cabinet", List.of("9b1143a1-f60c-4c6a-8344-c20a9f6817ee")),
            new FactSpec("", "Current heating", List.of("1c1070c9-1532-4fcd-bc3c-a12f0ea383b0")),
            new FactSpec("", "Outdoor unit location", List.of("aaa8f15f-fa0b-41ec-bb58-486e92a2e8d9")),
            new FactSpec("", "Indoor unit location", List.of("7715652d-e2de-475b-9653-781ce74620f3")),
            new FactSpec("", "Meter", List.of("2541a74d-d6fb-4c29-b866-1a159bdac688", "8725cdfd-dd2a-4a6f-8de6-a927291132ab")),
            new FactSpec("", "Roof tile", List.of("8386b490-4831-4fd2-b8b1-2b2029872d15")),
            new FactSpec("", "Solar thermal", List.of("4a8e978c-35ba-49ef-b311-dc0b423a03d7")),
            new FactSpec("", "Service connection box", List.of("2dd18f63-5bfd-474b-81d0-f7a8f4ebc287")),
            new FactSpec("", "Scaffolding area", List.of("b3d365c5-3e1b-44f1-a790-d3f8cb089a81")),
            new FactSpec("", "Wall penetration", List.of("409f7ad8-414c-4014-9461-a28450eae8d7", "5dd345d5-89fc-4db5-a60c-31599a7fdf5c")));

    /** Commitments made during the visit. Photo-taking and small talk are excluded. */
    private static final Pattern CONSULTANT_PROMISE = Pattern.compile(
            "\\b(we'll|we will|we won't|we will not|we're going to|we are going to|we don't need to|we do not need to"
                    + "|we've got .{0,60} planned|we have .{0,60} planned|i'll (send|get back|check|ask|call|email|arrange|sort|organi[sz]e|include|confirm|book|order)"
                    + "|i will (send|get back|check|ask|call|email|arrange|include|confirm)|included|free of charge|no extra cost"
                    + "|guarantee|promise|wir werden|wir machen|wir kümmern|ich kümmere|ich schicke|ich sende|ich melde mich"
                    + "|kostenlos|inklusive|garantier)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CUSTOMER_PROMISE = Pattern.compile(
            "\\b(i'll|i will|we'll|we will) (move|clear|send|forward|find|dig out|look up|make sure|have .{0,30} ready|leave .{0,30} open|tidy|empty|cut|trim|ask)"
                    + "|\\bich (räume|schicke|sende|suche|kümmere)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_A_PROMISE = Pattern.compile(
            "\\b(photo|picture|foto|bild|sideways|swap sides|out of the way|coffee|kaffee)\\b", Pattern.CASE_INSENSITIVE);

    /** Every checklist field id the handover refers to, so tests can check them against the template. */
    static Set<String> referencedItemIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (List<FactSpec> specs : List.of(FACTS, ACCESS, PHOTO_SUBJECTS)) specs.forEach(s -> ids.addAll(s.ids()));
        ids.add(PaperworkAssembler.PV_SIZE);
        return ids;
    }

    private final ChecklistEngine engine;
    private final WhatsAppQuestions questions;
    private final PaperworkRules rules;

    public HandoverAssembler(ChecklistEngine engine, PaperworkRules rules) {
        this.engine = engine;
        this.questions = new WhatsAppQuestions(engine);
        this.rules = rules;
    }

    public Handover assemble(HandoverInput in) {
        Answers answers = new Answers(engine, in);
        Map<String, HandoverInput.Photo> photosByName = in.photos().stream()
                .collect(Collectors.toMap(HandoverInput.Photo::filename, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        List<Risk> risks = risks(answers, in, photosByName);
        return new Handover(
                in.visitId(),
                header(in, answers),
                facts(answers, FACTS),
                risks,
                facts(answers, ACCESS).stream().flatMap(g -> g.facts().stream()).toList(),
                promises(answers),
                openPoints(answers, in),
                photos(answers, risks, photosByName),
                in.floorPlans() == null ? List.of() : in.floorPlans(),
                in.offers() == null ? List.of() : in.offers(),
                in.funding(),
                new PaperworkAssembler(rules).assemble(answers, in),
                in.now());
    }

    private Header header(HandoverInput in, Answers answers) {
        int required = 0;
        int done = 0;
        for (IndexedItem i : answers.items()) {
            if (!answers.visible(i.item().id()) || !i.item().isFillable()) continue;
            for (Task task : engine.tasksOf(i.item(), answers.answer(i.item().id()))) {
                if (!task.required()) continue;
                required++;
                if (task.done()) done++;
            }
        }
        int percent = required == 0 ? 100 : (int) Math.floor(100.0 * done / required);
        var details = in.details();
        return new Header(in.title(), in.customerName(), in.address(), in.visitDate(),
                details == null ? null : details.start(), details == null ? null : details.end(),
                Answers.consultant(details == null ? null : details.speakers()), answers.scope, percent,
                required - done);
    }

    private static List<FactGroup> facts(Answers answers, List<FactSpec> specs) {
        Map<String, List<Fact>> groups = new LinkedHashMap<>();
        for (FactSpec spec : specs) {
            answers.firstFilled(spec.ids()).ifPresent(id -> groups.computeIfAbsent(spec.group(), g -> new ArrayList<>())
                    .add(new Fact(id, spec.label(), answers.display(id), answers.origin(id), answers.evidence(id))));
        }
        return groups.entrySet().stream().map(e -> new FactGroup(e.getKey(), List.copyOf(e.getValue()))).toList();
    }

    private static List<Risk> risks(Answers answers, HandoverInput in, Map<String, HandoverInput.Photo> photos) {
        List<Risk> risks = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ChecklistFlag flag : answers.filled.flags()) {
            if (flag.text() == null || flag.text().isBlank() || !seen.add(Answers.lower(flag.text()))) continue;
            String level = flag.level() == null ? "medium" : Answers.lower(flag.level());
            risks.add(new Risk(level, "flag", flag.text().strip(), null, null));
        }
        for (IndexedItem i : answers.items()) {
            String id = i.item().id();
            FillStatus status = answers.status(id);
            if (status != FillStatus.CONFLICT && status != FillStatus.NEEDS_HUMAN) continue;
            FilledItem a = answers.answer(id);
            String note = a.note() == null || a.note().isBlank() ? null : a.note().strip();
            String photo = answers.evidencePhotos(id).stream().filter(photos::containsKey).findFirst().orElse(null);
            risks.add(status == FillStatus.CONFLICT
                    ? new Risk("medium", "conflict", i.item().title(), note, photo)
                    : new Risk("low", "check", i.item().title(), note, photo));
        }
        for (HandoverInput.Photo photo : in.photos()) {
            PhotoObservation o = photo.observation();
            if (o == null || o.hazards() == null || o.distractor()) continue;
            for (String hazard : o.hazards()) {
                if (hazard != null && !hazard.isBlank() && seen.add(Answers.lower(hazard))) {
                    risks.add(new Risk("medium", "hazard", hazard.strip(), "Seen in photo " + photo.filename(), photo.filename()));
                }
            }
        }
        if (in.mentionedHazards() != null) {
            for (String hazard : in.mentionedHazards()) {
                if (hazard != null && !hazard.isBlank() && seen.add(Answers.lower(hazard))) {
                    risks.add(new Risk("medium", "hazard", hazard.strip(), "Mentioned in the conversation", null));
                }
            }
        }
        risks.sort(Comparator.comparingInt(r -> switch (r.level()) {
            case "high" -> 0;
            case "low" -> 2;
            default -> 1;
        }));
        return List.copyOf(risks);
    }

    /** Commitments from the conversation, quoted verbatim. Needs the speaker roles to tell who promised what. */
    static List<Promise> promises(Answers answers) {
        List<Promise> promises = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (TranscriptSegment segment : answers.transcript()) {
            String text = segment.text() == null ? "" : segment.text().strip();
            if (text.isEmpty() || NOT_A_PROMISE.matcher(text).find()) continue;
            Owner speaker = answers.speakerOf(segment);
            Owner by = null;
            if (speaker != Owner.CUSTOMER && CONSULTANT_PROMISE.matcher(text).find()) by = Owner.CONSULTANT;
            else if (speaker != Owner.CONSULTANT && CUSTOMER_PROMISE.matcher(text).find()) by = Owner.CUSTOMER;
            if (by == null || speaker == null && !answers.knowsSpeakers() && by == Owner.CUSTOMER) continue;
            if (!seen.add(Answers.lower(text))) continue;
            promises.add(new Promise(speaker == null ? by : speaker, text, segment.timeSeconds()));
            if (promises.size() == MAX_PROMISES) break;
        }
        return List.copyOf(promises);
    }

    private List<OpenPoint> openPoints(Answers answers, HandoverInput in) {
        Map<String, OpenPoint> points = new LinkedHashMap<>();
        var options = questions.available(in.checklist(), answers.filled);
        for (var q : options.questions()) {
            points.put(q.id(), new OpenPoint(q.id(), q.label(), Owner.CUSTOMER, "Ask the customer"));
        }
        for (var check : options.siteChecks()) {
            points.putIfAbsent(check.id(), new OpenPoint(check.id(), check.label(), Owner.CONSULTANT, "Check on site"));
        }
        for (IndexedItem i : answers.items()) {
            String id = i.item().id();
            if (points.containsKey(id) || !i.item().isFillable() || !answers.visible(id)) continue;
            boolean open = engine.tasksOf(i.item(), answers.answer(id)).stream().anyMatch(t -> t.required() && !t.done());
            if (!open) continue;
            FillStatus status = answers.status(id);
            String action = status == FillStatus.CONFLICT ? "Resolve the conflict"
                    : status == FillStatus.NEEDS_HUMAN ? "Confirm on site" : "Missing in checklist";
            points.put(id, new OpenPoint(id, i.item().title(), Owner.CONSULTANT, action));
        }
        return List.copyOf(points.values());
    }

    /** Best photo per subject, risk evidence first. Unusable and distractor photos are skipped. */
    static List<KeyPhoto> photos(Answers answers, List<Risk> risks, Map<String, HandoverInput.Photo> photos) {
        Map<String, KeyPhoto> chosen = new LinkedHashMap<>();
        for (Risk risk : risks) {
            if (chosen.size() >= 2) break;
            add(chosen, photos, risk.photo(), risk.title(), "Risk");
        }
        for (FactSpec subject : PHOTO_SUBJECTS) {
            if (chosen.size() >= MAX_PHOTOS) break;
            for (String id : subject.ids()) {
                if (!answers.visible(id)) continue;
                List<String> files = new ArrayList<>(answers.photos(id));
                files.sort(Comparator.comparingDouble((String f) -> score(photos.get(f))).reversed());
                if (files.stream().anyMatch(f -> add(chosen, photos, f, subject.label(), subject.label()))) break;
            }
        }
        if (chosen.size() < 4) {
            for (HandoverInput.Photo photo : photos.values()) {
                if (chosen.size() >= 4) break;
                String subject = photo.observation() == null || photo.observation().subjectCategory() == null
                        ? "Site photo" : humanize(photo.observation().subjectCategory());
                add(chosen, photos, photo.filename(), subject, subject);
            }
        }
        return List.copyOf(chosen.values());
    }

    private static boolean add(Map<String, KeyPhoto> chosen, Map<String, HandoverInput.Photo> photos, String filename,
                               String caption, String subject) {
        if (filename == null || chosen.containsKey(filename)) return false;
        HandoverInput.Photo photo = photos.get(filename);
        if (photo == null || !usable(photo)) return false;
        chosen.put(filename, new KeyPhoto(photo.id(), filename, subject, caption));
        return true;
    }

    private static boolean usable(HandoverInput.Photo photo) {
        PhotoObservation o = photo.observation();
        return o == null || (o.usable() && !o.distractor() && o.duplicateOf() == null);
    }

    private static double score(HandoverInput.Photo photo) {
        if (photo == null || photo.observation() == null) return 0;
        PhotoObservation o = photo.observation();
        int defects = o.qualityDefects() == null ? 0 : o.qualityDefects().size();
        return o.confidence() - 0.1 * defects;
    }

    static String humanize(String category) {
        String text = category.replace('_', ' ').replace('-', ' ').strip();
        return text.isEmpty() ? "Site photo" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
