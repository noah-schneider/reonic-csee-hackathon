package de.pitpath.sitevisit.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String datasetsDir,
        String testSuiteDir,
        boolean seedDefaultChecklist,
        String corsAllowedOrigins,
        String visitImportDir
) {
    public AppProperties {
        datasetsDir = (datasetsDir == null || datasetsDir.isBlank()) ? "../datasets" : datasetsDir;
        testSuiteDir = (testSuiteDir == null || testSuiteDir.isBlank()) ? "../test-suite" : testSuiteDir;
        corsAllowedOrigins = (corsAllowedOrigins == null || corsAllowedOrigins.isBlank()) ? "*" : corsAllowedOrigins;
        visitImportDir = (visitImportDir == null || visitImportDir.isBlank()) ? testSuiteDir + "/cases" : visitImportDir;
    }
}
