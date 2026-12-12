package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.enums.FillStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Perspective alone cannot distinguish roof slope from camera tilt. Do not
 * promote an apparent angle to a measurement or assume degrees for an old "2". */
public final class RoofPitch {
    private RoofPitch() {}

    private static final String DEGREE = "(?:°|degrees?\\b|deg\\b|grad\\b)";
    private static final String PERCENT = "(?:%|percent\\b|prozent\\b)";
    private static final String NUMBER = "(\\d{1,3}(?:[.,]\\d+)?)";
    private static final Pattern SIMPLE = Pattern.compile(
            "(?iu)^\\s*(?:~|≈|ca\\.?|about|around|approx(?:imately)?\\.?|circa|etwa|rund|ungefähr)?\\s*"
                    + NUMBER + "\\s*(" + DEGREE + "|" + PERCENT + ")?\\s*$");
    private static final Pattern MEASURE = Pattern.compile("(?iu)(?<![\\p{L}\\d.,+−\\-])" + NUMBER
            + "\\s*(" + DEGREE + "|" + PERCENT + ")(?!\\s*(?:[cf]\\b|celsius|fahrenheit))");
    private static final Pattern APPROX = Pattern.compile("(?iu)~|≈|\\b(?:about|around|approx(?:imately)?|ca|circa|etwa|rund|ungefähr)\\b");
    private static final Pattern SLOPE = Pattern.compile("(?iu)" + PERCENT);
    private static final Pattern OTHER_MEASUREMENT = Pattern.compile(
            "(?iu)\\b(?:temperature|outside|outdoors|degrees? below|celsius|fahrenheit|azimuth|efficiency|discount"
                    + "|(?:außen|aussen)?temperatur|draußen|draussen|wirkungsgrad|rabatt|azimut)\\b");
    private static final Pattern SUBJECT = Pattern.compile(
            "(?iu)\\b(?:roof|pitch|slope|incline|fall|dach|\\p{L}*neigung|gefälle)\\b");
    private static final Pattern RANGE = Pattern.compile(
            "(?iu)\\d\\s*(?:°|%|degrees?|grad)?\\s*(?:to|bis|[-–—])\\s*\\d");
    // Legacy transcripts may spell out whole degrees. Match the actual
    // number, never just the word "degrees" somewhere else in the quote.
    private static final String[] SMALL = ("zero one two three four five six seven eight nine ten eleven twelve "
            + "thirteen fourteen fifteen sixteen seventeen eighteen nineteen").split(" ");
    private static final String[] TENS = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(" ");
    private static final String[] KLEIN = ("null eins zwei drei vier fünf sechs sieben acht neun zehn elf zwölf "
            + "dreizehn vierzehn fünfzehn sechzehn siebzehn achtzehn neunzehn").split(" ");
    private static final String[] ZEHNER = "null zehn zwanzig dreißig vierzig fünfzig sechzig siebzig achtzig neunzig".split(" ");

    private static boolean spokenDegrees(Measure claim, List<String> quotes) {
        if (claim.percent() || !claim.valid() || claim.value().stripTrailingZeros().scale() > 0) return false;
        int n = claim.value().intValue(), units = n % 10;
        String en = n < 20 ? SMALL[n] : TENS[n / 10] + (units == 0 ? "" : "[- ]" + SMALL[units]);
        String de = n < 20 ? (n == 1 ? "ein" : KLEIN[n])
                : (units == 0 ? "" : (units == 1 ? "ein" : KLEIN[units]) + "und") + ZEHNER[n / 10];
        var words = Pattern.compile("(?iu)(?<![\\p{L}\\-])(?<!ty )(?<!hundred )(?<!minus )(?:" + en + "|" + de + ")\\s+" + DEGREE);
        return quotes.stream().anyMatch(words.asPredicate());
    }

    public static boolean matches(ChecklistItem field) {
        return "Freetext".equals(field.type()) && ("Roof pitch".equalsIgnoreCase(field.title())
                || "Dachneigung".equalsIgnoreCase(field.title()));
    }

    private record Measure(BigDecimal value, boolean percent, boolean estimate) {
        boolean valid() { return percent || value.compareTo(BigDecimal.valueOf(90)) <= 0; }
        boolean same(Measure other) { return percent == other.percent && value.compareTo(other.value) == 0; }
    }

    private static List<Measure> measurements(String text) {
        var result = new ArrayList<Measure>();
        var m = MEASURE.matcher(text);
        boolean estimate = APPROX.matcher(text).find();
        while (m.find()) {
            result.add(new Measure(decimal(m.group(1)), SLOPE.matcher(m.group(2)).matches(), estimate));
        }
        return result;
    }

    /** Only call for unlocked fields. Preserve the actual citation, including qualifications. */
    public static FilledItem review(FilledItem answer, Predicate<Evidence> current) {
        if (answer == null || answer.value() == null || answer.status() == FillStatus.NOT_APPLICABLE
                || answer.status() == FillStatus.MISSING) return answer;
        String raw = answer.value().toString().strip();
        var simple = SIMPLE.matcher(raw);
        var quotes = new ArrayList<String>();
        if (answer.evidence() != null) {
            for (Evidence citation : answer.evidence()) {
                if (citation != null && "transcript".equals(citation.type()) && citation.quote() != null && current.test(citation)) {
                    String text = citation.quote();
                    if (!OTHER_MEASUREMENT.matcher(text).find() || SUBJECT.matcher(text).find()) quotes.add(text);
                }
            }
        }
        if (quotes.isEmpty()) {
            return check(answer, "Check on site. Measure the roof pitch or check a dimensioned plan. A photo alone is insufficient.");
        }
        List<Measure> found = quotes.stream().flatMap(text -> measurements(text).stream()).toList();
        if (!simple.matches()) {
            // Validate every named surface before preserving the full wording.
            var claimed = measurements(raw);
            if (!claimed.isEmpty() && claimed.stream().allMatch(m -> m.valid()
                    && found.stream().anyMatch(m::same))) {
                if (found.stream().anyMatch(Measure::estimate) && !APPROX.matcher(raw).find()) {
                    return new FilledItem("Approx. " + raw, answer.status(), answer.confidence(), answer.evidence(), answer.note());
                }
                return answer;
            }
            if (found.isEmpty() && claimed.size() == 1 && spokenDegrees(claimed.getFirst(), quotes)) {
                return answer;
            }
            return check(answer, "Check on site. Verify the roof pitch and its unit against the source.");
        }
        BigDecimal value = decimal(simple.group(1));
        if (quotes.stream().anyMatch(RANGE.asPredicate())) {
            return check(answer, "Check on site. The source gives a range. Verify the angle for this roof.");
        }
        var compatible = found.stream().filter(m -> m.value().compareTo(value) == 0).toList();
        if (found.isEmpty() && simple.group(2) != null && !SLOPE.matcher(simple.group(2)).matches()
                && spokenDegrees(new Measure(value, false, false), quotes)) return answer;
        if (compatible.isEmpty() || compatible.stream().map(Measure::percent).distinct().count() > 1) {
            return check(answer, "Check on site. The source does not establish a single unit for this angle.");
        }
        boolean percent = compatible.getFirst().percent();
        if (!compatible.getFirst().valid() || (simple.group(2) != null
                && percent != SLOPE.matcher(simple.group(2)).matches())) {
            return check(answer, "Check on site. Verify the unit and roof angle against the source.");
        }
        boolean approximate = APPROX.matcher(raw).find() || compatible.stream().anyMatch(Measure::estimate);
        if (simple.group(2) != null && (!approximate || APPROX.matcher(raw).find())) return answer;
        String display = (approximate ? "About " : "") + simple.group(1) + (percent ? "%" : "°");
        return new FilledItem(display, answer.status(), answer.confidence(), answer.evidence(), answer.note());
    }

    private static BigDecimal decimal(String raw) {
        return new BigDecimal(raw.replace(',', '.'));
    }

    private static FilledItem check(FilledItem answer, String reason) {
        if (answer.status() == FillStatus.CONFLICT) {
            return new FilledItem(null, FillStatus.CONFLICT, null, answer.evidence(), answer.note());
        }
        return new FilledItem(null, FillStatus.NEEDS_HUMAN, null, answer.evidence(), reason);
    }
}
