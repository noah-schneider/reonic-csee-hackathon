package de.pitpath.sitevisit.terminology;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.config.AppProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TerminologyServiceTest {

    @Test
    void loadsBilingualConceptsAndPreservesAmbiguity() {
        var terminology = new TerminologyService(new AppProperties("../datasets", "../test-suite", false, "*", null), new ObjectMapper());
        terminology.load();
        assertThat(terminology.conceptCount()).isEqualTo(128);
        var match = terminology.analyzeText("A Speicher, a fuse box and solar panels are here.");
        assertThat(match.ambiguousTerms()).containsKeys("speicher", "fuse box", "solar panels");
        assertThat(match.ambiguousTerms().get("speicher")).hasSizeGreaterThan(1);
        assertThat(match.ambiguousTerms().get("fuse box")).hasSize(3);
        assertThat(match.ambiguousTerms().get("solar panels")).hasSizeGreaterThan(1);
    }
}
