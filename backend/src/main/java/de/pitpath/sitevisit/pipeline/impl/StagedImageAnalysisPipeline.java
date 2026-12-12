package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.DetailOcrAnalyzer;
import de.pitpath.sitevisit.pipeline.spi.ImageAnalysisPipeline;
import de.pitpath.sitevisit.pipeline.spi.PhotoPreProcessor;
import de.pitpath.sitevisit.pipeline.spi.PhotoTriageAnalyzer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Default swappable ImageAnalysisPipeline strategy ("staged-openai"):
 * 1) Deterministic pre-processing (blur, darkness, perceptual-hash duplicates)
 * 2) Parallel per-photo vision triage on Java 21 virtual threads (bounded semaphore)
 * 3) Targeted high-detail OCR/detail second pass for meters, nameplates, POA forms, cabinets, tiles.
 * Supports surgical incremental runs by reusing existing PhotoObservations for already-analyzed photos.
 */
@Component
public class StagedImageAnalysisPipeline implements ImageAnalysisPipeline {

    private static final Logger log = LoggerFactory.getLogger(StagedImageAnalysisPipeline.class);
    private static final Set<String> DETAIL_SUBJECTS = Set.of(
            "electricity_meter", "meter_cabinet_open", "service_connection_box",
            "power_of_attorney", "roof_tile_closeup", "nameplate", "inverter", "heating_system"
    );

    private final PhotoPreProcessor preProcessor;
    private final PhotoTriageAnalyzer triageAnalyzer;
    private final DetailOcrAnalyzer detailOcrAnalyzer;
    private final PipelineProperties properties;
    private final PipelineTracer tracer;
    private final OpenAiProperties models;

    public StagedImageAnalysisPipeline(
            PhotoPreProcessor preProcessor,
            PhotoTriageAnalyzer triageAnalyzer,
            DetailOcrAnalyzer detailOcrAnalyzer,
            PipelineProperties properties,
            PipelineTracer tracer,
            OpenAiProperties models
    ) {
        this.preProcessor = preProcessor;
        this.triageAnalyzer = triageAnalyzer;
        this.detailOcrAnalyzer = detailOcrAnalyzer;
        this.properties = properties;
        this.tracer = tracer;
        this.models = models;
    }

    @Override
    public String strategyName() {
        return "staged-openai";
    }

    @Override
    public String observationVersion() {
        return String.join(":", strategyName(), "v2", models.visionModel(), models.visionEffort(),
                models.ocrModel(), models.ocrEffort(), Boolean.toString(properties.enableSecondPassOcr()));
    }

    @Override
    public ImageAnalysisResult analyze(ImageAnalysisContext context) {
        List<PhotoInput> photos = context.photos();
        if (photos == null || photos.isEmpty()) {
            return new ImageAnalysisResult(List.of(), Map.of("strategy", strategyName(), "photoCount", "0"));
        }

        TraceContext stageSpan = tracer.startSpan(
                context.traceContext(),
                "stage-2-image-analysis",
                Map.of("photoCount", photos.size(), "incremental", context.incremental(), "strategy", strategyName()),
                Map.of("strategy", strategyName())
        );

        try {
            emit(context, "image_preprocess", "running", 12, "Inspecting image sharpness, brightness & duplicates");
            Map<String, PixelStats> pixelStats = preProcessor.preProcess(photos);

            Semaphore semaphore = new Semaphore(properties.maxVisionConcurrency());
            AtomicInteger done = new AtomicInteger(0);
            Map<String, PhotoObservation> resultsByFile = new ConcurrentHashMap<>();

            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>();
                for (PhotoInput photo : photos) {
                    futures.add(executor.submit(() -> {
                        try {
                            semaphore.acquire();
                            try {
                                PhotoObservation obs;
                                if (context.incremental() && photo.existingObservation() != null) {
                                    obs = photo.existingObservation();
                                } else {
                                    obs = triageAnalyzer.analyzePhoto(
                                            context.checklist(),
                                            photo,
                                            pixelStats.get(photo.filename()),
                                            stageSpan
                                    );
                                    if (properties.enableSecondPassOcr() && shouldRunDetailPass(obs)) {
                                        TraceContext ocrSpan = tracer.startSpan(
                                                stageSpan,
                                                "stage-2b-detail-ocr",
                                                Map.of("subject", obs.subjectCategory()),
                                                Map.of()
                                        );
                                        try {
                                            obs = detailOcrAnalyzer.refineWithDetailPass(
                                                    photo,
                                                    obs,
                                                    "High-precision OCR & physical inspection for " + obs.subjectCategory(),
                                                    ocrSpan
                                            );
                                            tracer.finishSpan(ocrSpan, Map.of("ocrCount", obs.ocrReadings().size(), "usable", obs.usable()), "DEFAULT", null, Map.of());
                                        } catch (Exception ex) {
                                            log.warn("Second-pass detail OCR failed for {}: {}", photo.filename(), ex.getMessage());
                                            tracer.finishSpan(ocrSpan, null, "WARNING", ex.getClass().getSimpleName(), Map.of());
                                        }
                                    }
                                }
                                resultsByFile.put(photo.filename(), obs);
                                int completed = done.incrementAndGet();
                                int pct = 15 + (int) Math.round((completed * 30.0) / photos.size());
                                emit(context, "image_analysis", "running", pct,
                                        "Analyzed photo " + completed + "/" + photos.size() + ": " + photo.filename());
                            } finally {
                                semaphore.release();
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("Interrupted while analyzing " + photo.filename(), ie);
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    f.get();
                }
            }

            List<PhotoObservation> ordered = photos.stream()
                    .map(p -> resultsByFile.get(p.filename()))
                    .filter(Objects::nonNull)
                    .toList();

            long usableCount = ordered.stream().filter(PhotoObservation::usable).count();
            long distractorCount = ordered.stream().filter(PhotoObservation::distractor).count();
            tracer.finishSpan(
                    stageSpan,
                    Map.of("totalPhotos", ordered.size(), "usablePhotos", usableCount, "distractors", distractorCount),
                    "DEFAULT", null, Map.of()
            );

            return new ImageAnalysisResult(
                    ordered,
                    Map.of(
                            "strategy", strategyName(),
                            "photoCount", String.valueOf(ordered.size()),
                            "usableCount", String.valueOf(usableCount),
                            "distractorCount", String.valueOf(distractorCount)
                    )
            );
        } catch (Exception e) {
            tracer.finishSpan(stageSpan, null, "ERROR", e.getMessage(), Map.of());
            throw new IllegalStateException("Image analysis stage failed: " + e.getMessage(), e);
        }
    }

    private boolean shouldRunDetailPass(PhotoObservation obs) {
        if (obs.distractor()) return false;
        if (obs.duplicateOf() != null) return false;
        if (obs.needsDetailOcr()) return true;
        String cat = obs.subjectCategory() == null ? "" : obs.subjectCategory().toLowerCase(Locale.ROOT);
        for (String key : DETAIL_SUBJECTS) {
            if (cat.contains(key)) return true;
        }
        return !obs.ocrReadings().isEmpty();
    }

    private void emit(ImageAnalysisContext ctx, String stage, String status, int pct, String msg) {
        if (ctx.progressListener() != null) {
            ctx.progressListener().accept(PipelineStageEvent.of(stage, status, pct, msg));
        }
    }
}
