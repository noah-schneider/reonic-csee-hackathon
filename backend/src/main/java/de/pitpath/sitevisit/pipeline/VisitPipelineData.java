package de.pitpath.sitevisit.pipeline;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.ExtraDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.ImageAnalysisResult;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineExecutionOutput;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitSourceRepository;
import de.pitpath.sitevisit.services.PhotoReferences;
import de.pitpath.sitevisit.services.VisitChecklistState;
import de.pitpath.sitevisit.services.VisitJson;
import de.pitpath.sitevisit.storage.ContentStorageService;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepare stored evidence and persist reusable observations and the final checklist. */
@Service
@RequiredArgsConstructor
public class VisitPipelineData {
    private final PipelineStrategies strategies;
    private final PipelineTracer tracer;
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final ContentStorageService storage;
    private final PhotoReferences photoReferences;
    private final VisitJson json;
    private final VisitChecklistState state;

    List<PhotoInput> photoInputs(UUID visitId, boolean incremental) {
        return photos.findByVisitIdOrderByFilenameAsc(visitId).stream()
                .map(photo -> new PhotoInput(photo.getId(), photo.getFilename(), photo.getContentType(),
                        photo.getSha256(), () -> storage.get(photo.getStorageKey()),
                        incremental ? json.reusableObservation(photo.getObservationJson(),
                                strategies.image.observationVersion()) : null))
                .toList();
    }

    record VisitText(TranscriptDocument transcript, List<ExtraDocument> extras) {}

    VisitText loadSources(UUID visitId, TraceContext trace, Runnable checkCurrent) {
        TranscriptDocument transcript = null;
        List<ExtraDocument> extras = new ArrayList<>();
        TraceContext span = tracer.startSpan(trace, "stage-1-prepare-sources", Map.of(), Map.of());
        try {
            for (VisitSourceEntity source : sources.findByVisitIdOrderByCreatedAtAsc(visitId)) {
                checkCurrent.run();
                if (source.getSourceType() == SourceType.TRANSCRIPT) {
                    transcript = json.read(source.getRawContentJson(), TranscriptDocument.class);
                    continue;
                }
                if (source.getSourceType() == SourceType.AUDIO_VOICE_NOTE && source.getExtractedText() == null) {
                    String transcription = strategies.speech.transcribe(storage.get(source.getStorageKey()), source.getFilename().substring(source.getFilename().lastIndexOf('/') + 1), source.getContentType(), span);
                    source.setExtractedText(transcription);
                    photoReferences.resolve(source);
                    sources.save(source);
                }
                String text = source.getExtractedText();
                if (source.getPhotoFilename() != null) {
                    text = "Operator note for photo " + source.getPhotoFilename() + "\n" + text;
                }
                extras.add(new ExtraDocument(source.getFilename(),
                        source.getSourceType() == SourceType.AUDIO_VOICE_NOTE ? "voice_note" : "document", text));
            }
            tracer.finishSpan(span, Map.of("segments", transcript == null ? 0 : transcript.safeSegments().size(),
                    "extraDocuments", extras.size()), "DEFAULT", null, Map.of());
            return new VisitText(transcript, List.copyOf(extras));
        } catch (RuntimeException e) {
            tracer.finishSpan(span, null, "ERROR", e.getClass().getSimpleName(), Map.of());
            throw e;
        }
    }

    // Per-photo observations are independent of later uploads. Keep the work
    // even if new evidence supersedes the visit before synthesis can finish.
    @Transactional
    public void saveObservations(List<PhotoInput> photoInputs, ImageAnalysisResult result) {
        Instant now = Instant.now();
        Map<String, PhotoObservation> observations = new HashMap<>();
        result.observations().forEach(obs -> observations.put(obs.filename(), obs));
        for (PhotoInput input : photoInputs) {
            if (input.existingObservation() != null) continue;
            PhotoObservation observation = observations.get(input.filename());
            if (observation != null) {
                VisitPhotoEntity photo = photos.findById(input.photoId()).orElseThrow();
                photo.setObservationJson(json.writeObservation(observation, strategies.image.observationVersion()));
                photo.setAnalyzedAt(now);
                photos.save(photo);
            }
        }
    }

    Map<String, FilledItem> previous(VisitEntity visit, boolean incremental) {
        return incremental ? json.filled(visit.getFilledChecklistJson()).items() : Map.of();
    }

    // The coordinator already holds the visit lock. Re-read the operator's edits at publication.
    FilledChecklist publish(VisitEntity visit, PipelineRunEntity run, Checklist checklist, PipelineExecutionOutput output) {
        UUID visitId = visit.getId();
        // The first pass may be the first time a spoken subject can be matched to a photo.
        for (var source : sources.findByVisitIdOrderByCreatedAtAsc(visitId)) {
            if (source.getSourceType() == SourceType.AUDIO_VOICE_NOTE && source.getPhotoFilename() == null) {
                photoReferences.resolve(source);
            }
        }
        // Publish only the winning run. A superseded comparison must not alter another series.
        var checks = output.imageResult().seriesChecks();
        for (var photo : photos.findByVisitIdOrderByFilenameAsc(visitId)) {
            var check = checks.get(photo.getFilename());
            photo.setSeriesCheckJson(check == null ? null : json.write(check));
        }
        FilledChecklist filled = state.apply(checklist, output.filledChecklist(), state.locked(visitId));
        String filledJson = json.write(filled);
        run.setImageArtifactsJson(json.write(output.imageResult()));
        run.setTextArtifactsJson(json.write(output.textResult()));
        run.setResultChecklistJson(filledJson);
        run.setVerificationJson(json.write(output.verificationReport()));
        run.setStatus(RunStatus.COMPLETED);
        run.setCurrentStage("complete");
        run.setProgressPercent(100);
        run.setCompletedAt(Instant.now());
        visit.setFilledChecklistJson(filledJson);
        visit.setLatestRunId(run.getId());
        return filled;
    }
}
