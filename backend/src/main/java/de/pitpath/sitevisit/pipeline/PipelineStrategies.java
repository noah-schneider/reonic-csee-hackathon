package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import de.pitpath.sitevisit.pipeline.spi.ImageAnalysisPipeline;
import de.pitpath.sitevisit.pipeline.spi.SpeechTranscriber;
import de.pitpath.sitevisit.pipeline.spi.TextClaimExtractor;
import java.util.*;
import java.util.function.Function;
import org.springframework.stereotype.Service;

/** Resolve every configured strategy once at startup, including duplicate-name checks. */
@Service
final class PipelineStrategies {
    final ImageAnalysisPipeline image;
    final TextClaimExtractor text;
    final ChecklistSynthesizer synthesis;
    final SpeechTranscriber speech;

    PipelineStrategies(PipelineProperties properties, List<ImageAnalysisPipeline> images,
                       List<TextClaimExtractor> texts, List<ChecklistSynthesizer> synthesizers,
                       List<SpeechTranscriber> transcribers) {
        image = select(images, ImageAnalysisPipeline::strategyName, properties.imageStrategy());
        text = select(texts, TextClaimExtractor::strategyName, properties.textStrategy());
        synthesis = select(synthesizers, ChecklistSynthesizer::strategyName, properties.synthesisStrategy());
        speech = select(transcribers, SpeechTranscriber::strategyName, properties.sttStrategy());
    }

    private static <T> T select(List<T> beans, Function<T, String> name, String configured) {
        Map<String, T> registry = new LinkedHashMap<>();
        for (T bean : beans) {
            String key = name.apply(bean);
            if (registry.putIfAbsent(key, bean) != null) throw new IllegalStateException("Duplicate pipeline strategy " + key);
        }
        T selected = registry.get(configured);
        if (selected == null) throw new IllegalStateException("Unknown pipeline strategy " + configured + ". Available: " + registry.keySet());
        return selected;
    }
}
