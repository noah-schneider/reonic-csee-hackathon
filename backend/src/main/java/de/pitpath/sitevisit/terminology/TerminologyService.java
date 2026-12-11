package de.pitpath.sitevisit.terminology;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.AppProperties;
import jakarta.annotation.PostConstruct;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Loads datasets/terminology/terminology.{en,de}.json and computes ambiguous surface forms
 * (words listed under multiple concept ids, such as "Speicher", "fuse box", "solar panels").
 */
@Service
public class TerminologyService {

    private static final Logger log = LoggerFactory.getLogger(TerminologyService.class);

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    private List<TerminologyEntry> enEntries = List.of();
    private List<TerminologyEntry> deEntries = List.of();
    private Map<String, Set<String>> surfaceToConceptIds = Map.of();
    private Map<String, TerminologyEntry> enById = Map.of();

    public TerminologyService(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void load() {
        Path termDir = Path.of(appProperties.datasetsDir()).resolve("terminology").normalize();
        this.enEntries = readFile(termDir.resolve("terminology.en.json"));
        this.deEntries = readFile(termDir.resolve("terminology.de.json"));

        Map<String, TerminologyEntry> byId = new LinkedHashMap<>();
        for (TerminologyEntry e : enEntries) {
            byId.put(e.id(), e);
        }
        this.enById = Collections.unmodifiableMap(byId);

        Map<String, Set<String>> index = new HashMap<>();
        indexEntries(enEntries, index);
        indexEntries(deEntries, index);
        this.surfaceToConceptIds = index;

        long ambiguousCount = index.values().stream().filter(s -> s.size() > 1).count();
        log.info("Loaded terminology: {} EN concepts, {} DE concepts, {} ambiguous surface forms",
                enEntries.size(), deEntries.size(), ambiguousCount);
    }

    private List<TerminologyEntry> readFile(Path path) {
        if (!Files.exists(path)) {
            log.warn("Terminology file not found at {}", path.toAbsolutePath());
            return List.of();
        }
        try {
            return objectMapper.readValue(path.toFile(), new TypeReference<>() {});
        } catch (Exception e) {
            log.error("Failed to read terminology file {}", path, e);
            return List.of();
        }
    }

    private void indexEntries(List<TerminologyEntry> entries, Map<String, Set<String>> index) {
        for (TerminologyEntry e : entries) {
            addForm(index, e.term(), e.id());
            if (e.synonyms() != null) e.synonyms().forEach(s -> addForm(index, s, e.id()));
            if (e.shorthand() != null) e.shorthand().forEach(s -> addForm(index, s, e.id()));
            if (e.layperson() != null) e.layperson().forEach(s -> addForm(index, s, e.id()));
        }
    }

    private void addForm(Map<String, Set<String>> index, String raw, String id) {
        if (raw == null) return;
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (norm.length() < 3) return;
        index.computeIfAbsent(norm, k -> new LinkedHashSet<>()).add(id);
    }

    /**
     * Scans transcript/document text and returns matched ambiguous terms and relevant domain glossary hints
     * to inject concisely into Stage 3 (Text Extraction) and Stage 4 (Cross-Modal Synthesis).
     */
    public TerminologyMatchResult analyzeText(String combinedText) {
        if (combinedText == null || combinedText.isBlank() || surfaceToConceptIds.isEmpty()) {
            return new TerminologyMatchResult(Map.of(), List.of());
        }
        String lower = combinedText.toLowerCase(Locale.ROOT);

        Map<String, List<String>> ambiguousHits = new LinkedHashMap<>();
        Set<String> matchedIds = new LinkedHashSet<>();

        for (Map.Entry<String, Set<String>> entry : surfaceToConceptIds.entrySet()) {
            String form = entry.getKey();
            if (containsWordOrPhrase(lower, form)) {
                matchedIds.addAll(entry.getValue());
                if (entry.getValue().size() > 1) {
                    List<String> conceptDescriptions = entry.getValue().stream()
                            .map(id -> {
                                TerminologyEntry e = enById.get(id);
                                return e != null ? id + " (" + e.term() + ")" : id;
                            })
                            .toList();
                    ambiguousHits.put(form, conceptDescriptions);
                }
            }
        }

        List<TerminologyEntry> matchedEntries = matchedIds.stream()
                .map(enById::get)
                .filter(Objects::nonNull)
                .limit(45)
                .toList();

        return new TerminologyMatchResult(ambiguousHits, matchedEntries);
    }

    private boolean containsWordOrPhrase(String haystack, String needle) {
        int idx = haystack.indexOf(needle);
        while (idx >= 0) {
            boolean leftOk = idx == 0 || !Character.isLetterOrDigit(haystack.charAt(idx - 1));
            int end = idx + needle.length();
            boolean rightOk = end == haystack.length() || !Character.isLetterOrDigit(haystack.charAt(end));
            if (leftOk && rightOk) return true;
            idx = haystack.indexOf(needle, idx + 1);
        }
        return false;
    }

    public String buildPromptGlossary(TerminologyMatchResult match) {
        StringBuilder sb = new StringBuilder();
        if (!match.ambiguousTerms().isEmpty()) {
            sb.append("AMBIGUOUS HOMEOWNER TERMS DETECTED (DO NOT resolve from speech alone — verify with photos/units or flag needs_human):\n");
            match.ambiguousTerms().forEach((term, concepts) ->
                    sb.append("- \"").append(term).append("\" could mean: ")
                            .append(String.join(" OR ", concepts)).append("\n"));
            sb.append("\n");
        }
        if (!match.matchedConcepts().isEmpty()) {
            sb.append("RELEVANT SITE-VISIT TERMINOLOGY:\n");
            for (TerminologyEntry e : match.matchedConcepts()) {
                sb.append("- ").append(e.term());
                if (e.de() != null && !e.de().isBlank()) sb.append(" [DE: ").append(e.de()).append("]");
                if (e.layperson() != null && !e.layperson().isEmpty()) {
                    sb.append(" | layperson: ").append(e.layperson().stream().limit(4).collect(Collectors.joining(", ")));
                }
                if (e.note() != null && !e.note().isBlank()) {
                    sb.append(" | note: ").append(e.note());
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    public int conceptCount() {
        return enEntries.size();
    }

    public record TerminologyMatchResult(
            Map<String, List<String>> ambiguousTerms,
            List<TerminologyEntry> matchedConcepts
    ) {}
}
