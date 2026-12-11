package de.pitpath.sitevisit.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.pipeline")
public record PipelineProperties(
        String imageStrategy,
        String textStrategy,
        String synthesisStrategy,
        String sttStrategy,
        int maxVisionConcurrency,
        int maxSynthesisConcurrency,
        boolean enableSecondPassOcr,
        boolean enableAutoRepair,
        boolean cacheAiResponses,
        int cacheTtlHours
) {
    public PipelineProperties {
        imageStrategy = (imageStrategy == null || imageStrategy.isBlank()) ? "staged-openai" : imageStrategy;
        textStrategy = (textStrategy == null || textStrategy.isBlank()) ? "openai" : textStrategy;
        synthesisStrategy = (synthesisStrategy == null || synthesisStrategy.isBlank()) ? "openai" : synthesisStrategy;
        sttStrategy = (sttStrategy == null || sttStrategy.isBlank()) ? "openai" : sttStrategy;
        maxVisionConcurrency = maxVisionConcurrency <= 0 ? 6 : maxVisionConcurrency;
        maxSynthesisConcurrency = maxSynthesisConcurrency <= 0 ? 4 : maxSynthesisConcurrency;
        cacheTtlHours = cacheTtlHours <= 0 ? 168 : cacheTtlHours;
    }
}
