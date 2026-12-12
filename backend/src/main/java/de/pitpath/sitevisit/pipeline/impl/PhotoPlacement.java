package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import de.pitpath.sitevisit.ai.IndexSelection;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.util.*;
import java.util.regex.Pattern;

/** Resolve a visual comparison back to template IDs. Repeated registration slots share a decision. */
final class PhotoPlacement {
    private static final Pattern REGISTER = Pattern.compile("\\b[12]\\.8\\.\\d+\\b");
    private static final Pattern NAMEPLATE = Pattern.compile("(?iu)\\b(?:name[ -]?plate|rating plate|typenschild)\\b");
    private static final Pattern FOOTING = Pattern.compile(
            "(?iu)\\b(?:scaffolding (?:area|access|footing)|gerüst(?:stellfläche|fläche|bereich|standort))\\b");
    private static final Pattern SERIAL_FIELD = Pattern.compile(
            "\\b(?:meter (?:number|serial|id|no)|(?:zähler|zaehler|mess)[ -]?(?:nummer|nr))\\b");
    private static final Pattern ENERGY_FIELD = Pattern.compile("\\b(?:energy|reading|zählerstand)\\b");
    private static final Pattern ENERGY_VALUE = Pattern.compile(
            "(?i)[+-]?(?:\\d{1,3}(?:['’]\\d{3})+(?:[.,]\\d+)?|\\d+(?:[.,\\h]\\d+)*)\\h*(kwh)?");
    private static final Map<String, String> QUALITY_OPTIONS = Map.of(
            "No distracting reflections", "glare",
            "Correct brightness (adjust the brightness settings)", "exposure",
            "No fingers, shadows or other objects in the picture", "obstruction",
            "Important areas photographed from different angles", "angle_views");

    record Slot(int index, String field, String description, String label) {}
    record View(int index, String file, String sha256, String subject, String summary, List<String> facts, boolean usable,
                Boolean readable, List<String> defects, List<OcrReading> readings, List<Integer> candidates) {}
    private record Subject(String title, String description, String label) {}
    private enum Assessment { DOCUMENTED, REVIEW, RETAKE, SUPPORTING, WRONG_REGISTER }
    private record Match(int photo, Assessment assessment, boolean primary) {}

    private final List<ChecklistItem> fields;
    private final List<PhotoObservation> photos;
    private final Map<String, Slot> byPart = new LinkedHashMap<>();
    private final List<Slot> slots = new ArrayList<>();

    static boolean isQualityCheck(ChecklistItem item) {
        return "Checkbox".equals(item.type()) && "Photo quality check".equalsIgnoreCase(item.title())
                && !item.safeParts().isEmpty()
                && item.safeParts().stream().allMatch(p -> QUALITY_OPTIONS.containsKey(p.displayLabel()));
    }

    PhotoPlacement(List<ChecklistItem> fields, List<PhotoObservation> photos) {
        this.fields = fields;
        this.photos = photos;
        Map<Subject, Slot> shared = new HashMap<>();
        for (ChecklistItem item : fields) {
            if (!"Image".equals(item.type())) continue;
            for (ChecklistPart part : item.safeParts()) {
                var subject = new Subject(item.title(), item.description(), part.displayLabel());
                Slot slot = shared.computeIfAbsent(subject, key -> {
                    var created = new Slot(slots.size(), key.title(), key.description(), key.label());
                    slots.add(created);
                    return created;
                });
                byPart.put(part.id(), slot);
            }
        }
    }

    List<Slot> slots() {
        return List.copyOf(slots);
    }

    List<View> views() {
        var views = new ArrayList<View>();
        for (PhotoObservation photo : photos) {
            List<Integer> candidates = photo.candidatePartIds().stream().map(byPart::get)
                    .filter(Objects::nonNull).map(Slot::index).distinct().toList();
            views.add(new View(views.size(), photo.filename(), photo.sha256(), photo.subjectCategory(),
                    photo.summary(), photo.visualFacts(), photo.usable(), photo.usableForReading(), photo.qualityDefects(),
                    photo.ocrReadings().stream().filter(OcrReading::legible).toList(), candidates));
        }
        return views;
    }

    Map<String, FilledItem> apply(JsonNode result, Map<String, FilledItem> drafts) {
        Map<Slot, List<Match>> selected = new HashMap<>();
        if (!result.path("placements").isArray()) throw new IllegalStateException("Missing placements");
        for (JsonNode placement : result.path("placements")) {
            int index = IndexSelection.index(placement.path("slot"), slots.size(), "slot");
            Slot slot = slots.get(index);
            if (selected.put(slot, select(slot, placement)) != null) throw new IllegalStateException("Duplicate slot");
        }
        if (selected.size() != slots.size()) throw new IllegalStateException("Incomplete photo review");

        Set<Integer> obstructed = result.has("obstruction")
                ? IndexSelection.read(result, "obstruction", photos.size()) : Set.of();
        Map<Integer, Set<Slot>> uses = new HashMap<>();
        selected.forEach((slot, matches) -> matches.stream().filter(match ->
                match.assessment() == Assessment.DOCUMENTED || match.assessment() == Assessment.REVIEW).forEach(match ->
                uses.computeIfAbsent(match.photo(), ignored -> new HashSet<>()).add(slot)));
        Map<String, FilledItem> answers = new LinkedHashMap<>();
        for (ChecklistItem item : fields) {
            if (isQualityCheck(item)) {
                answers.put(item.id(), quality(item, result));
                continue;
            }
            Map<String, List<String>> values = new LinkedHashMap<>();
            Set<Evidence> citations = new LinkedHashSet<>();
            List<String> pending = new ArrayList<>();
            Set<Integer> failedDetails = new HashSet<>();
            for (ChecklistPart part : item.safeParts()) {
                Slot detail = byPart.get(part.id());
                if (NAMEPLATE.matcher(detail.label()).find()) {
                    selected.get(detail).stream().filter(m -> m.assessment() == Assessment.RETAKE)
                            .forEach(m -> failedDetails.add(m.photo()));
                }
            }
            for (ChecklistPart part : item.safeParts()) {
                Slot slot = byPart.get(part.id());
                List<Match> matches = selected.get(slot);
                boolean dedicated = matches.stream().anyMatch(match -> dedicated(slot, match));
                boolean requiresClearGround = FOOTING.matcher(slot.label()).find();
                boolean separateView = matches.stream().anyMatch(m ->
                        m.assessment() == Assessment.DOCUMENTED && !failedDetails.contains(m.photo()));
                Set<String> documentedViews = new HashSet<>();
                for (Match match : matches) {
                    if (match.assessment() == Assessment.DOCUMENTED) {
                        documentedViews.add(viewGroup(photos.get(match.photo())));
                    }
                }
                int max = part.maxAttachments() == null ? 50 : part.maxAttachments();
                List<String> files = new ArrayList<>();
                List<String> retakes = new ArrayList<>();
                for (Match match : matches) {
                    PhotoObservation photo = photos.get(match.photo());
                    citations.add(Evidence.photo(photo.filename()));
                    if (match.assessment() == Assessment.SUPPORTING) continue;
                    // Any uploaded filename satisfies a checklist task, even on an item under review.
                    // A failed attempt remains accessible from evidence without satisfying that task.
                    if (match.assessment() == Assessment.RETAKE || (requiresClearGround && obstructed.contains(match.photo()))) {
                        retakes.add("Retake “" + slot.label() + "”. Check " + photo.filename() + ".");
                        continue;
                    }
                    // A partial detail is still useful as the only layout view, but adds no proof
                    // of a readable label when another frame already documents the equipment.
                    if (separateView && failedDetails.contains(match.photo())) continue;
                    // A weaker copy of an already documented angle stays accessible as evidence.
                    if (match.assessment() == Assessment.REVIEW && !REGISTER.matcher(slot.label()).find()
                            && documentedViews.contains(viewGroup(photo))) continue;
                    if (files.size() >= max) continue;
                    if (dedicated && !dedicated(slot, match) && uses.get(match.photo()).size() > 1) continue;
                    files.add(photo.filename());
                    if (match.assessment() == Assessment.REVIEW) {
                        pending.add("Confirm “" + slot.label() + "” in " + photo.filename() + ".");
                    }
                }
                if (!files.isEmpty()) values.put(part.id(), List.copyOf(files));
                else pending.addAll(retakes);
            }
            if (!values.isEmpty() || !pending.isEmpty()) {
                String note = pending.isEmpty() ? null : String.join(" ", pending);
                answers.put(item.id(), new FilledItem(values.isEmpty() ? null : values,
                        pending.isEmpty() ? FillStatus.FILLED : FillStatus.NEEDS_HUMAN,
                        null, List.copyOf(citations), note));
            } else if (!citations.isEmpty()) {
                var draft = drafts.get(item.id());
                var status = draft != null && draft.status() == FillStatus.NEEDS_HUMAN
                        ? FillStatus.NEEDS_HUMAN : FillStatus.MISSING;
                answers.put(item.id(), new FilledItem(null, status, null, List.copyOf(citations),
                        "The photos provide context. The requested view is still missing."));
            } else if (drafts.containsKey(item.id()) && drafts.get(item.id()).value() instanceof Map<?, ?> prior && !prior.isEmpty()) {
                answers.put(item.id(), new FilledItem(null, FillStatus.NEEDS_HUMAN, null,
                        drafts.get(item.id()).evidence(), "No matching view was verified. Check the original photos."));
            }
        }
        return answers;
    }

    private boolean dedicated(Slot slot, Match match) {
        if (match.assessment() != Assessment.DOCUMENTED) return false;
        if (match.primary()) return true;
        var candidates = photos.get(match.photo()).candidatePartIds();
        return !candidates.isEmpty() && candidates.stream().allMatch(id -> slot.equals(byPart.get(id)));
    }

    private List<Match> select(Slot slot, JsonNode value) {
        Set<Integer> primary = value.has("primary")
                ? IndexSelection.read(value, "primary", photos.size()) : Set.of();
        Set<Integer> documented = IndexSelection.read(value, "documented", photos.size());
        Set<Integer> review = IndexSelection.read(value, "review", photos.size());
        Set<Integer> supporting = IndexSelection.read(value, "supporting", photos.size());
        List<Match> matches = new ArrayList<>();
        Set<Integer> all = new LinkedHashSet<>(primary);
        all.addAll(documented);
        all.addAll(review);
        if (all.size() != primary.size() + documented.size() + review.size() || !Collections.disjoint(all, supporting)) {
            throw new IllegalStateException("Conflicting photo assessments");
        }
        for (int i : all) {
            PhotoObservation photo = photos.get(i);
            Assessment assessment = assess(slot, photo);
            if (assessment == Assessment.WRONG_REGISTER) continue;
            if (assessment == Assessment.DOCUMENTED && review.contains(i)) {
                assessment = Assessment.REVIEW;
            }
            matches.add(new Match(i, assessment, primary.contains(i)));
        }
        for (int i : supporting) matches.add(new Match(i, Assessment.SUPPORTING, false));
        matches.sort(Comparator.comparing(Match::assessment).thenComparing(match -> !dedicated(slot, match)));
        return matches;
    }

    // A view of the correct enclosure does not establish a readable metering register.
    private Assessment assess(Slot slot, PhotoObservation photo) {
        if (!photo.usable()) return Assessment.RETAKE;
        if (NAMEPLATE.matcher(slot.label()).find()
                && (Boolean.FALSE.equals(photo.usableForReading()) || photo.ocrReadings().stream()
                .noneMatch(r -> r.legible() && r.value() != null && !r.value().isBlank()))) {
            return Assessment.RETAKE;
        }
        var register = REGISTER.matcher(slot.label());
        if (!register.find()) return Assessment.DOCUMENTED;
        if (Boolean.FALSE.equals(photo.usableForReading())) return Assessment.RETAKE;
        Set<String> registers = new HashSet<>();
        Set<String> numbers = new HashSet<>();
        boolean reading = false;
        for (OcrReading r : photo.ocrReadings()) {
            if (!r.legible() || r.value() == null || r.value().isBlank()) continue;
            String field = Objects.toString(r.field(), "").toLowerCase(Locale.ROOT).replace('_', ' ');
            String value = r.value().strip();
            if (SERIAL_FIELD.matcher(field).find()) {
                if (value.matches("[\\p{L}\\d /-]+") && value.chars().anyMatch(Character::isDigit)) {
                    numbers.add(value.replace(" ", "").toUpperCase(Locale.ROOT));
                }
                continue;
            }
            // Some OCR models put the register in the field label, beside the value.
            var labelCode = REGISTER.matcher(field);
            while (labelCode.find()) registers.add(labelCode.group());
            var code = REGISTER.matcher(value);
            while (code.find()) registers.add(code.group());
            // A meter constant such as 1000 imp/kWh is not a displayed energy reading.
            var energy = ENERGY_VALUE.matcher(code.replaceAll("").strip());
            if (energy.matches() && (energy.group(1) != null || ENERGY_FIELD.matcher(field).find())) reading = true;
        }
        if (!registers.isEmpty() && !registers.contains(register.group())) return Assessment.WRONG_REGISTER;
        if (registers.size() > 1 || numbers.size() > 1) return Assessment.REVIEW;
        return !registers.isEmpty() && !numbers.isEmpty() && reading ? Assessment.DOCUMENTED : Assessment.RETAKE;
    }

    private FilledItem quality(ChecklistItem item, JsonNode result) {
        Set<Integer> damaged = new LinkedHashSet<>();
        List<String> problems = new ArrayList<>();
        List<String> checked = new ArrayList<>();
        for (String defect : List.of("blur", "glare", "exposure", "obstruction")) {
            var affected = IndexSelection.read(result, defect, photos.size());
            damaged.addAll(affected);
            if (!affected.isEmpty()) {
                String files = String.join(", ", affected.stream().map(i -> photos.get(i).filename()).toList());
                problems.add("Check " + defect + " in " + files + ".");
            }
        }
        for (ChecklistPart part : item.safeParts()) {
            String check = QUALITY_OPTIONS.get(part.displayLabel());
            var indices = IndexSelection.read(result, check, photos.size());
            boolean pass = "angle_views".equals(check)
                    ? indices.stream().filter(i -> !damaged.contains(i) && photos.get(i).usable())
                            .map(i -> viewGroup(photos.get(i))).distinct().count() >= 2
                    : indices.isEmpty();
            if (pass) checked.add(part.id());
        }
        var citations = photos.stream().map(p -> Evidence.photo(p.filename())).toList();
        String note = problems.isEmpty() ? null : String.join(" ", problems);
        return new FilledItem(checked, FillStatus.FILLED, null, citations, note);
    }

    // Similar displays may carry different readings without providing a different camera angle.
    private String viewGroup(PhotoObservation photo) {
        var stats = photo.pixelStats();
        return stats != null && stats.likelyDuplicateOf() != null ? stats.likelyDuplicateOf() : photo.filename();
    }
}
