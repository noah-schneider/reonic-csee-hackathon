package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** A photo on screen is context, never evidence of a link on its own. */
@Component
@RequiredArgsConstructor
public class PhotoReferences {
    private final VisitPhotoRepository photos;
    private final VisitJson json;
    private static final Pattern CURRENT = Pattern.compile(
            "\\b(?:(?:this|the current|the selected) (?:photo|picture|image|shot)|"
            + "(?:diesem?|dieses|dieser|dem aktuellen) (?:foto|bild|aufnahme))\\b");
    private static final Pattern PHOTO = Pattern.compile("photo|picture|image|foto|bild|aufnahme");
    private static final Map<String, Pattern> SUBJECTS = Map.of(
            "electricity_meter", Pattern.compile("\\b(?:electricity )?meter(?! cabinet)\\b|(?:strom)?zähler(?!schrank)"),
            "meter_cabinet", Pattern.compile("meter cabinet|zähle(r|r-)schrank"),
            "roof", Pattern.compile("\\broof\\b|dach"),
            "service_connection_box", Pattern.compile("service connection box|hausanschlusskasten"));

    public void resolve(VisitSourceEntity source) {
        if (source.getExtractedText() == null || source.getPhotoFilename() != null) return;
        var candidates = photos.findByVisitIdOrderByFilenameAsc(source.getVisitId());
        source.setPhotoFilename(match(source.getExtractedText(), source.getPhotoContext(), candidates.stream()
                .map(p -> new Candidate(p.getFilename(), subject(p))).toList()));
    }

    private String subject(VisitPhotoEntity photo) {
        var observation = json.read(photo.getObservationJson(), PhotoObservation.class);
        return observation == null || observation.subjectCategory() == null ? "" : observation.subjectCategory();
    }

    record Candidate(String file, String subject) {}

    static String match(String text, String current, List<Candidate> photos) {
        String words = text.toLowerCase(Locale.ROOT);
        var named = photos.stream().filter(p -> words.contains(p.file().toLowerCase(Locale.ROOT))).toList();
        if (!named.isEmpty()) return named.size() == 1 ? named.getFirst().file() : null;
        if (CURRENT.matcher(words).find() && current != null) return current;
        if (!PHOTO.matcher(words).find()) return null;
        var subjects = SUBJECTS.entrySet().stream().filter(e -> e.getValue().matcher(words).find())
                .map(Map.Entry::getKey).toList();
        if (subjects.size() != 1) return null;
        var matching = photos.stream().filter(p -> p.subject().startsWith(subjects.getFirst())).toList();
        return matching.size() == 1 ? matching.getFirst().file() : null;
    }
}
