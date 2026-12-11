package de.pitpath.sitevisit.terminology;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TerminologyEntry(
        String id,
        String category,
        String term,
        String en,
        String de,
        String definition,
        List<String> synonyms,
        List<String> shorthand,
        List<String> layperson,
        String note
) {}
