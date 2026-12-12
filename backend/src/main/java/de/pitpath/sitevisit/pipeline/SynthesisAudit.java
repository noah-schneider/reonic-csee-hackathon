package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import java.util.*;

/** Per invocation. Only the coordinator writes here, outside the parallel block workers. */
public final class SynthesisAudit {
    private final Map<String, List<VisitEvidence.Claim>> routes = new LinkedHashMap<>();
    private final Map<String, String> premises = new LinkedHashMap<>();
    private final Set<String> findings = new LinkedHashSet<>();

    private Map<String, PipelineModels.SeriesCheck> seriesChecks = Map.of();

    public void recordSeries(Map<String, PipelineModels.SeriesCheck> checks) {
        seriesChecks = Map.copyOf(checks);
    }

    PipelineModels.ImageAnalysisResult reviewed(PipelineModels.ImageAnalysisResult images) {
        return seriesChecks.isEmpty() ? images
                : new PipelineModels.ImageAnalysisResult(images.observations(), images.strategyMetadata(), seriesChecks);
    }

    public void routed(Map<String, List<VisitEvidence.Claim>> decisions) {
        routes.clear();
        decisions.forEach((id, claims) -> routes.put(id, List.copyOf(claims)));
    }

    public void premiseOnly(String id, String explanation) {
        premises.put(id, explanation);
        findings.add(id + ": Disputed premise only. " + explanation);
    }

    public String premiseNote(String id) {
        return premises.get(id);
    }

    public void replacedExplanation(String id, String prior) {
        findings.add(id + ": Earlier explanation before premise review. " + prior);
    }

    public void ambiguousDestination(int claim) {
        findings.add("Claim " + claim + " omitted from routing because several destinations were selected.");
    }

    public void routingFailed() {
        findings.add("Decision routing failed. Used the original source bundle without routing hints.");
    }

    public void incompleteItem(String id, boolean recovered) {
        findings.add(id + ": Missing or duplicate answer ID. "
                + (recovered ? "Recovered for verification." : "Left for manual review."));
    }

    /** A cited source is a coverage signal, not proof the writer preserved its meaning. */
    public List<String> notes(Map<String, FilledItem> verified) {
        var notes = new ArrayList<>(findings);
        routes.forEach((id, claims) -> {
            FilledItem answer = verified.get(id);
            for (var claim : claims) {
                boolean cited = answer != null && answer.value() instanceof String value && !value.isBlank()
                        && answer.evidence() != null && answer.evidence().stream()
                        .anyMatch(e -> overlaps(e, claim.source()));
                notes.add(id + ": Routed claim " + claim.index() + (cited ? " cited." : " not cited."));
            }
        });
        return notes;
    }

    private static boolean overlaps(Evidence a, Evidence b) {
        return Objects.equals(a.type(), b.type()) && Objects.equals(a.segment(), b.segment())
                && Objects.equals(a.file(), b.file()) && a.quote() != null && !a.quote().isBlank()
                && b.quote() != null && !b.quote().isBlank()
                && (a.quote().contains(b.quote()) || b.quote().contains(a.quote()));
    }
}
