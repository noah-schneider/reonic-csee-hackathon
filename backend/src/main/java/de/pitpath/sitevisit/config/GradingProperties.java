package de.pitpath.sitevisit.config;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Offline evaluation only. Never resolve a grader from the candidate's model. */
@ConfigurationProperties("app.grading")
public record GradingProperties(@DefaultValue("gpt-6-sol") String model, @DefaultValue("medium") String effort) {

    public boolean deterministicOnly() {
        return "off".equalsIgnoreCase(model);
    }

    public void checkIndependent(OpenAiProperties pipeline, Map<String, String> fixtureModels) {
        if (deterministicOnly()) return;
        for (String used : List.of(pipeline.textModel(), pipeline.visionModel(), pipeline.ocrModel(), pipeline.conflictModel())) {
            requireDifferent(used);
        }
        // Older fixtures recorded only the writer and photo checker. A mixed roll can list several.
        for (String models : fixtureModels.values()) {
            for (String used : models.split(",")) requireDifferent(used);
        }
    }

    private void requireDifferent(String used) {
        if (family(model).equalsIgnoreCase(family(used))) {
            throw new IllegalArgumentException("Use a grader distinct from the inference and fixture models");
        }
    }

    private static String family(String id) {
        return id.strip().replaceFirst("-\\d{4}-\\d{2}-\\d{2}$", "");
    }
}
