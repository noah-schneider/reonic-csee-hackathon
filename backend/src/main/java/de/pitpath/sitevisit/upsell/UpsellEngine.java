package de.pitpath.sitevisit.upsell;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.upsell.UpsellRules.Condition;
import de.pitpath.sitevisit.upsell.UpsellRules.Offer;
import de.pitpath.sitevisit.upsell.UpsellRules.Support;
import de.pitpath.sitevisit.upsell.UpsellRules.Text;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Evaluates the rules table over one visit. Pure and deterministic: the same checklist and photo findings always give
 * the same suggestions, so the API can recompute them on every read instead of storing them.
 */
public final class UpsellEngine {

    static final Set<String> ALL_SOURCES = Set.of("answers", "notes", "quotes", "flags", "photos");
    private static final Set<FillStatus> ANSWERED = EnumSet.of(FillStatus.FILLED, FillStatus.CONFLICT, FillStatus.NEEDS_HUMAN);
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?])\\s+|[;\\n]+");
    private static final Pattern NEGATION = Pattern.compile(
            "\\b(no|not|never|without|nor|don't|doesn't|didn't|won't|isn't|aren't|wasn't|kein\\w*|nicht|ohne)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile("(?<![\\d.])(1[89]\\d{2}|20\\d{2})(?!\\d)");
    private static final Pattern AGE = Pattern.compile("\\b(\\d{1,2}) years old\\b", Pattern.CASE_INSENSITIVE);
    private static final int MAX_EVIDENCE = 4;

    private final UpsellRules rules;
    private final ChecklistEngine checklistEngine;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    public UpsellEngine(UpsellRules rules, ChecklistEngine checklistEngine) {
        this.rules = rules;
        this.checklistEngine = checklistEngine;
    }

    public UpsellRules rules() {
        return rules;
    }

    /** Suggestions for one visit, best first. */
    public List<Suggestion> evaluate(VisitInput input) {
        Evaluation evaluation = new Evaluation(input);
        return rules.offers().stream()
                .map(evaluation::offer)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingDouble(Suggestion::score).reversed())
                .toList();
    }

    /**
     * @param scope   the trades ordered for this visit (pv, hp, both) or null to infer them from the checklist
     * @param year    the visit year, used for "older than N years"
     * @param photos  one finding per usable photo: the photo analysis summary, facts and hazards as text
     */
    public record VisitInput(String scope, int year, Checklist checklist, FilledChecklist fill, List<PhotoFinding> photos) {}

    public record PhotoFinding(String filename, String text) {}

    /** {@code strength}: 3 customer asked, 2 seen in a photo or stated fact, 1 inferred from the project, 0 service. */
    public record Suggestion(Offer offer, int strength, Text reason, List<Evidence> evidence, double score) {}

    private record Snippet(String source, String text, List<Evidence> evidence) {}

    private record FactResult(boolean holds, List<Evidence> evidence) {
        static final FactResult NO = new FactResult(false, List.of());
    }

    private final class Evaluation {
        private final VisitInput input;
        private final String scope;
        private final List<Snippet> snippets = new ArrayList<>();
        private final Map<String, IndexedItem> items;
        private final Set<String> hidden;
        private final Map<String, FactResult> facts = new HashMap<>();
        private final Set<String> evaluating = new HashSet<>();

        Evaluation(VisitInput input) {
            this.input = input;
            this.items = checklistEngine.indexById(input.checklist());
            this.hidden = checklistEngine.hiddenItemIds(input.checklist(), input.fill());
            this.scope = input.scope() != null ? input.scope() : inferScope();
            collectSnippets();
        }

        Suggestion offer(Offer offer) {
            if (!offer.requires().stream().allMatch(this::holds)) return null;
            if (!offer.requiresAny().isEmpty() && offer.requiresAny().stream().noneMatch(this::holds)) return null;
            if (offer.excludes().stream().anyMatch(this::holds)) return null;
            List<Support> active = offer.support().stream().filter(support -> holds(support.fact()))
                    .sorted(Comparator.comparingInt(Support::strength).reversed()).toList();
            if (active.isEmpty() && !offer.alwaysAvailable()) return null;
            LinkedHashSet<Evidence> evidence = new LinkedHashSet<>();
            active.forEach(support -> evidence.addAll(fact(support.fact()).evidence()));
            if (evidence.isEmpty() && !offer.alwaysAvailable()) return null;
            // A service needs no visit evidence; a link to a roof photo would only distract.
            if (offer.service()) evidence.clear();
            int strength = active.isEmpty() ? 0 : active.get(0).strength();
            Text reason = active.isEmpty() ? offer.description() : active.get(0).reason();
            // The same photo or transcript segment can arrive trimmed and untrimmed; cite it once.
            Map<String, Evidence> unique = new LinkedHashMap<>();
            evidence.forEach(e -> unique.putIfAbsent(e.type() + ":" + e.file() + ":" + e.segment(), e));
            List<Evidence> cited = unique.values().stream().limit(MAX_EVIDENCE).toList();
            return new Suggestion(offer, strength, reason, cited, score(offer, strength));
        }

        boolean holds(String name) {
            return fact(name).holds();
        }

        FactResult fact(String name) {
            FactResult cached = facts.get(name);
            if (cached != null) return cached;
            if (!evaluating.add(name)) return FactResult.NO;
            boolean holds = false;
            LinkedHashSet<Evidence> evidence = new LinkedHashSet<>();
            for (Condition condition : rules.facts().getOrDefault(name, List.of())) {
                FactResult result = condition(condition);
                if (result.holds()) {
                    holds = true;
                    evidence.addAll(result.evidence());
                }
            }
            evaluating.remove(name);
            FactResult result = holds ? new FactResult(true, List.copyOf(evidence)) : FactResult.NO;
            facts.put(name, result);
            return result;
        }

        private FactResult condition(Condition condition) {
            if (condition.scope() != null) {
                return new FactResult(scope != null && (condition.scope().contains(scope)
                        || ("both".equals(scope) && (condition.scope().contains("pv") || condition.scope().contains("hp")))), List.of());
            }
            if (condition.fact() != null) return fact(condition.fact());
            if (condition.allFacts() != null) {
                LinkedHashSet<Evidence> evidence = new LinkedHashSet<>();
                for (String name : condition.allFacts()) {
                    FactResult result = fact(name);
                    if (!result.holds()) return FactResult.NO;
                    evidence.addAll(result.evidence());
                }
                return new FactResult(true, List.copyOf(evidence));
            }
            if (condition.item() != null) return item(condition);
            if (condition.text() != null) return text(condition);
            if (condition.year() != null) return year(condition);
            return FactResult.NO;
        }

        private FactResult item(Condition condition) {
            IndexedItem indexed = items.get(condition.item());
            FilledItem answer = input.fill().items().get(condition.item());
            if (indexed == null || answer == null || hidden.contains(condition.item()) || !ANSWERED.contains(answer.status())
                    || !hasValue(answer.value())) {
                return FactResult.NO;
            }
            if (condition.options() != null) {
                Collection<?> values = answer.value() instanceof Collection<?> list ? list : List.of(answer.value());
                boolean selected = values.stream()
                        .map(value -> checklistEngine.findPart(indexed.item(), value).map(ChecklistPart::displayLabel).orElse(String.valueOf(value)))
                        .anyMatch(label -> condition.options().stream().anyMatch(label::equalsIgnoreCase));
                if (!selected) return FactResult.NO;
                // A decision such as "replacement needed" is best shown by its photo; a cited quote may be the
                // homeowner's claim the photo contradicts.
                return new FactResult(true, photosFirst(evidenceOf(answer)));
            }
            return new FactResult(true, evidenceOf(answer));
        }

        private FactResult text(Condition condition) {
            Pattern pattern = pattern(condition.text());
            boolean negatable = !Boolean.FALSE.equals(condition.negation());
            Set<String> sources = sources(condition);
            LinkedHashSet<Evidence> evidence = new LinkedHashSet<>();
            boolean holds = false;
            for (Snippet snippet : snippets) {
                if (!sources.contains(snippet.source())) continue;
                if (matches(pattern, snippet.text(), negatable)) {
                    holds = true;
                    evidence.addAll(preferMatching(snippet.evidence(), pattern));
                }
            }
            return holds ? new FactResult(true, List.copyOf(evidence)) : FactResult.NO;
        }

        private FactResult year(Condition condition) {
            Pattern subject = pattern(condition.year());
            int olderThan = condition.olderThan() == null ? 0 : condition.olderThan();
            Set<String> sources = sources(condition);
            LinkedHashSet<Evidence> evidence = new LinkedHashSet<>();
            boolean holds = false;
            for (Snippet snippet : snippets) {
                if (!sources.contains(snippet.source())) continue;
                for (String sentence : SENTENCE.split(snippet.text())) {
                    Integer age = ageNear(subject, sentence);
                    if (age != null && age > olderThan) {
                        holds = true;
                        evidence.addAll(snippet.evidence());
                    }
                }
            }
            return holds ? new FactResult(true, List.copyOf(evidence)) : FactResult.NO;
        }

        /** Age in years of the dated thing closest to a subject mention in this sentence, or null. */
        private Integer ageNear(Pattern subject, String sentence) {
            List<int[]> subjects = new ArrayList<>();
            Matcher s = subject.matcher(sentence);
            while (s.find()) subjects.add(new int[]{s.start(), s.end()});
            if (subjects.isEmpty()) return null;
            Integer best = null;
            int bestDistance = Integer.MAX_VALUE;
            Matcher y = YEAR.matcher(sentence);
            while (y.find()) {
                int year = Integer.parseInt(y.group(1));
                if (year > input.year()) continue;
                int distance = distance(subjects, y.start(), y.end());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = input.year() - year;
                }
            }
            Matcher a = AGE.matcher(sentence);
            while (a.find()) {
                int distance = distance(subjects, a.start(), a.end());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = Integer.parseInt(a.group(1));
                }
            }
            return best;
        }

        private static int distance(List<int[]> subjects, int start, int end) {
            int best = Integer.MAX_VALUE;
            for (int[] subject : subjects) {
                int d = end <= subject[0] ? subject[0] - end : start >= subject[1] ? start - subject[1] : 0;
                best = Math.min(best, d);
            }
            return best;
        }

        private void collectSnippets() {
            for (IndexedItem indexed : checklistEngine.indexAllItems(input.checklist())) {
                ChecklistItem item = indexed.item();
                FilledItem answer = input.fill().items().get(item.id());
                if (!item.isFillable() || answer == null || hidden.contains(item.id()) || !ANSWERED.contains(answer.status())) continue;
                List<Evidence> evidence = evidenceOf(answer);
                if ("Freetext".equals(item.type()) && answer.value() instanceof String text && !text.isBlank()) {
                    snippets.add(new Snippet("answers", text, evidence));
                }
                if (answer.note() != null && !answer.note().isBlank()) snippets.add(new Snippet("notes", answer.note(), evidence));
                for (Evidence citation : answer.evidence() == null ? List.<Evidence>of() : answer.evidence()) {
                    if (citation.quote() != null && !citation.quote().isBlank()) {
                        snippets.add(new Snippet("quotes", citation.quote(), List.of(citation)));
                    }
                }
            }
            for (ChecklistFlag flag : input.fill().flags() == null ? List.<ChecklistFlag>of() : input.fill().flags()) {
                if (flag.text() != null) snippets.add(new Snippet("flags", flag.text(), List.of()));
            }
            for (PhotoFinding photo : input.photos() == null ? List.<PhotoFinding>of() : input.photos()) {
                if (photo.text() != null && !photo.text().isBlank()) {
                    snippets.add(new Snippet("photos", photo.text(), List.of(Evidence.photo(photo.filename()))));
                }
            }
        }

        /** A block counts as ordered when any of its visible fields has an answer. */
        private String inferScope() {
            boolean pv = false;
            boolean hp = false;
            for (IndexedItem indexed : checklistEngine.indexAllItems(input.checklist())) {
                FilledItem answer = input.fill().items().get(indexed.item().id());
                if (answer == null || hidden.contains(indexed.item().id()) || !ANSWERED.contains(answer.status())) continue;
                if ("PV".equals(indexed.blockName())) pv = true;
                if ("Heat pump".equals(indexed.blockName())) hp = true;
            }
            return pv && hp ? "both" : pv ? "pv" : hp ? "hp" : null;
        }

        private Set<String> sources(Condition condition) {
            return condition.in() == null || condition.in().isEmpty() ? ALL_SOURCES : Set.copyOf(condition.in());
        }
    }

    /** True when the pattern occurs in a sentence where it is not negated (when negation matters). */
    static boolean matches(Pattern pattern, String text, boolean negatable) {
        for (String sentence : SENTENCE.split(text)) {
            Matcher m = pattern.matcher(sentence);
            while (m.find()) {
                if (!negatable || !negated(sentence, m.start())) return true;
            }
        }
        return false;
    }

    /** A negation word within the same clause and at most six words before the match. */
    static boolean negated(String sentence, int matchStart) {
        String before = sentence.substring(0, matchStart);
        int comma = Math.max(before.lastIndexOf(','), before.lastIndexOf(':'));
        if (comma >= 0) before = before.substring(comma + 1);
        String[] words = before.trim().split("\\s+");
        String window = String.join(" ", Arrays.copyOfRange(words, Math.max(0, words.length - 6), words.length));
        return NEGATION.matcher(window).find();
    }

    private Pattern pattern(String regex) {
        return patterns.computeIfAbsent(regex, r -> Pattern.compile(r, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    /** Matching quotes first, each cut to the clause that matched so the link shows why. */
    private static List<Evidence> preferMatching(List<Evidence> evidence, Pattern pattern) {
        List<Evidence> sorted = new ArrayList<>(evidence.stream()
                .map(e -> e.quote() == null ? e : new Evidence(e.type(), e.file(), e.segment(), excerpt(e.quote(), pattern)))
                .toList());
        sorted.sort(Comparator.comparingInt(e -> e.quote() != null && pattern.matcher(e.quote()).find() ? 0 : 1));
        return sorted;
    }

    /** "I'd like to keep the collectors, and I do want a battery." → "…and I do want a battery." */
    static String excerpt(String quote, Pattern pattern) {
        if (quote.length() <= 60) return quote;
        Matcher m = pattern.matcher(quote);
        if (!m.find()) return quote;
        int start = m.start();
        while (start > 0 && ",;:.!?".indexOf(quote.charAt(start - 1)) < 0) start--;
        int end = m.end();
        while (end < quote.length() && ",;:.!?".indexOf(quote.charAt(end)) < 0) end++;
        if (end < quote.length() && ".!?".indexOf(quote.charAt(end)) >= 0) end++;
        String clause = quote.substring(start, end).trim();
        if (clause.length() < 20 || clause.length() >= quote.trim().length()) return quote;
        boolean cutEnd = end < quote.length() && !clause.matches(".*[.!?]$");
        return (start > 0 ? "…" : "") + clause + (cutEnd ? "…" : "");
    }

    private static List<Evidence> photosFirst(List<Evidence> evidence) {
        List<Evidence> sorted = new ArrayList<>(evidence);
        sorted.sort(Comparator.comparingInt(e -> "photo".equals(e.type()) ? 0 : 1));
        return sorted;
    }

    private static List<Evidence> evidenceOf(FilledItem answer) {
        if (answer.evidence() != null && !answer.evidence().isEmpty()) return answer.evidence();
        if (answer.value() instanceof Map<?, ?> slots) {
            List<Evidence> photos = new ArrayList<>();
            slots.values().forEach(files -> {
                if (files instanceof Collection<?> names) names.forEach(name -> photos.add(Evidence.photo(String.valueOf(name))));
            });
            return photos;
        }
        return List.of();
    }

    private static boolean hasValue(Object value) {
        if (value == null) return false;
        if (value instanceof String s) return !s.isBlank();
        if (value instanceof Collection<?> c) return !c.isEmpty();
        if (value instanceof Map<?, ?> m) return m.values().stream().anyMatch(UpsellEngine::hasValue);
        return true;
    }

    /** Value weighted by how well the visit supports the offer. Service items always rank last. */
    static double score(Offer offer, int strength) {
        double value = (offer.price().oneOffLow() + offer.price().oneOffHigh()) / 2.0
                + (offer.price().monthlyLow() + offer.price().monthlyHigh()) / 2.0 * 24;
        double weight = switch (strength) {
            case 3 -> 1.0;
            case 2 -> 0.8;
            case 1 -> 0.55;
            default -> 0.2;
        };
        double score = weight * Math.log10(Math.max(10, value));
        return offer.service() ? score * 0.1 : score;
    }
}
