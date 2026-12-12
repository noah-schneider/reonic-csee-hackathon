package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectChoicesTest {
    @Test
    void onlyEquivalentQuestionsInParallelTradeSectionsShareScope() throws Exception {
        var mapper = new ObjectMapper();
        String template = """
                {"blocks":[
                  {"name":"Registration","segments":[{"name":"PV system","items":[
                    {"type":"Radio","id":"p","title":"Plan","parts":[{"id":"a","text":"Basic"},{"id":"b","text":"Plus"}]}]}]},
                  {"name":"Registration","segments":[{"name":"Heat pump","items":[
                    {"type":"Radio","id":"h","title":"Plan","parts":[{"id":"c","text":"Plus"},{"id":"d","text":"Basic"}]}]}]}
                ]}
                """;
        var parallel = mapper.readValue(template, Checklist.class);
        assertThat(ProjectChoices.from(parallel).ids()).containsExactlyInAnyOrder("p", "h");
        for (String unrelated : new String[]{template.replaceFirst("Basic", "Premium"),
                template.replaceFirst("Registration", "Installation"), template.replace("Heat pump", "PV system"),
                template.replace("Radio", "Checkbox")}) {
            assertThat(ProjectChoices.from(mapper.readValue(unrelated, Checklist.class)).ids()).isEmpty();
        }
    }
}
