package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.util.ArrayList;
import java.util.List;

/** Source facts are independent of checklist questions. Undated documents and photos keep a null time. */
public record VisitEvidence(List<Claim> claims, List<Comparison> comparisons) {
    public enum Certainty { REPORTED, OBSERVED, AMBIGUOUS, UNDECIDED, SUPERSEDED }
    public enum Relation { CORRECTION, CONTRADICTION, COMPLEMENTARY, INSUFFICIENT }

    public record Claim(int index, String subject, String attribute, String value, Evidence source,
                        Double timeSeconds, Certainty certainty, Double confidence) {}

    public record Comparison(int first, int second, Relation relation, String reason) {}

    public VisitEvidence {
        claims = List.copyOf(claims);
        comparisons = List.copyOf(comparisons);
    }

    public static VisitEvidence collect(SynthesisContext context) {
        var facts = new ArrayList<Claim>();
        for (var claim : context.textResult().claims()) {
            var citation = DeterministicVerifier.verifyQuote(
                    new Evidence("transcript", claim.file(), claim.segment(), claim.quote()), context);
            if (citation == null || claim.claim() == null || claim.claim().isBlank()) continue;
            Double seconds = citation.segment() == null ? null
                    : context.transcript().safeSegments().get(citation.segment()).timeSeconds();
            var state = claim.supersededByLaterStatement() ? Certainty.SUPERSEDED
                    : claim.undecided() ? Certainty.UNDECIDED
                    : claim.usesAmbiguousTerm() ? Certainty.AMBIGUOUS : Certainty.REPORTED;
            facts.add(new Claim(facts.size(), claim.topic(), "statement", claim.claim(), citation, seconds, state, null));
        }
        for (var photo : context.imageResult().observations()) {
            if (!photo.usable() || photo.distractor() || photo.duplicateOf() != null) continue;
            var citation = Evidence.photo(photo.filename());
            for (String fact : photo.visualFacts()) {
                if (!fact.isBlank()) facts.add(new Claim(facts.size(), photo.subjectCategory(), "appearance",
                        fact, citation, null, Certainty.OBSERVED, photo.confidence()));
            }
            if (Boolean.FALSE.equals(photo.usableForReading())) continue;
            for (var reading : photo.ocrReadings()) {
                if (reading.legible() && reading.value() != null && !reading.value().isBlank()) {
                    facts.add(new Claim(facts.size(), photo.subjectCategory(), reading.field(), reading.value(),
                            citation, null, Certainty.OBSERVED, reading.confidence()));
                }
            }
        }
        return new VisitEvidence(facts, List.of());
    }

    /** Enforce chronology when known. A stale claim cannot be promoted back into a live contradiction. */
    public boolean permits(Comparison link) {
        if (link.first() == link.second() || link.reason() == null || link.reason().isBlank()) return false;
        var a = claims.get(link.first());
        var b = claims.get(link.second());
        if (a.source().equals(b.source())) return false;
        return switch (link.relation()) {
            case CORRECTION -> a.source().segment() != null && b.source().segment() != null
                    && a.source().segment() < b.source().segment() && a.timeSeconds() <= b.timeSeconds()
                    && b.certainty() == Certainty.REPORTED;
            case CONTRADICTION -> current(a) && current(b);
            case COMPLEMENTARY -> a.certainty() != Certainty.SUPERSEDED && b.certainty() != Certainty.SUPERSEDED;
            case INSUFFICIENT -> true;
        };
    }

    private static boolean current(Claim claim) {
        return claim.certainty() == Certainty.REPORTED || claim.certainty() == Certainty.OBSERVED;
    }

    public boolean corrected(Evidence citation) {
        if (citation.segment() == null || citation.quote() == null || citation.quote().isBlank()) return false;
        return comparisons.stream().filter(c -> c.relation() == Relation.CORRECTION)
                .map(c -> claims.get(c.first()).source())
                .anyMatch(original -> citation.segment().equals(original.segment())
                        && original.quote() != null && !original.quote().isBlank()
                        && (citation.quote().contains(original.quote()) || original.quote().contains(citation.quote())));
    }
}
