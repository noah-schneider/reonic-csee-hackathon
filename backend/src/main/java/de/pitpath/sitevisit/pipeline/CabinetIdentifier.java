package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.util.List;
import java.util.regex.Pattern;

/** A meter serial and a cabinet asset label can appear together in the same source. */
final class CabinetIdentifier {
    private static final Pattern FIELD = Pattern.compile(
            "(?iu)\\b(?:(?:meter[ _-]+)?(?:cabinet|enclosure)[ _-]+(?:asset[ _-]+)?(?:number|no|id|identifier|label|code)|(?:zähler)?schrank[ _-]*(?:nummer|nr|id))\\b");
    private static final Pattern LABEL = Pattern.compile(
            "(?iu)\\b(?:cabinet (?:door|sticker)|(?:label|sticker) (?:on|inside) (?:the )?(?:meter )?cabinet|schranktür)\\b");
    private static final Pattern CODE = Pattern.compile("(?iu)(?<![\\p{L}\\d])[\\p{L}\\d]+(?:[-/][\\p{L}\\d]+)*(?![\\p{L}\\d])");

    private CabinetIdentifier() {}

    static boolean isCabinetField(String title) {
        return title != null && FIELD.matcher(title).find();
    }

    static boolean supported(FilledItem answer, List<PhotoObservation> photos) {
        String code = firstCode(String.valueOf(answer.value()));
        if (code == null) return false;
        for (Evidence citation : answer.evidence()) {
            if ("transcript".equals(citation.type()) && citation.quote() != null) {
                var field = FIELD.matcher(citation.quote());
                var label = LABEL.matcher(citation.quote());
                int start = field.find() ? field.end() : label.find() ? label.end() : -1;
                if (start < 0) continue;
                String tail = citation.quote().substring(start).split("[.;!?]", 2)[0];
                if (code.equalsIgnoreCase(firstCode(tail)) && !tail.toLowerCase(java.util.Locale.ROOT)
                        .matches(".*\\b(meter|serial|zählernummer)\\b.*" + Pattern.quote(code.toLowerCase(java.util.Locale.ROOT)) + ".*")) {
                    return true;
                }
            }
            if ("photo".equals(citation.type()) && photos.stream()
                    .filter(p -> p.filename().equals(citation.file()) && p.usable() && !p.distractor())
                    .filter(p -> !Boolean.FALSE.equals(p.usableForReading()) && p.duplicateOf() == null)
                    .filter(p -> p.ocrReadings() != null).flatMap(p -> p.ocrReadings().stream())
                    .anyMatch(r -> r.legible() && isCabinetField(r.field()) && code.equalsIgnoreCase(r.value()))) return true;
        }
        return false;
    }

    private static String firstCode(String text) {
        return CODE.matcher(text).results().map(m -> m.group())
                .filter(token -> token.chars().anyMatch(Character::isDigit)).findFirst().orElse(null);
    }
}
