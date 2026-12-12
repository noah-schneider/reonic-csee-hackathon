package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.pipeline.PipelineOrchestrator;
import de.pitpath.sitevisit.pipeline.PipelineExecution;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.repositories.VisitSourceRepository;
import de.pitpath.sitevisit.responses.VisitSourceResponse;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VisitSourceService {
    private final VisitRepository visits;
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final VisitFiles files;
    private final ImageThumbnailService images;
    private final VisitJson json;
    private final PhotoReferences photoReferences;
    private final PipelineOrchestrator pipeline;
    private final PipelineExecution execution;

    @Transactional
    public VisitSourceResponse appendTranscript(UUID id, TranscriptDocument incoming, boolean updateChecklist) {
        VisitEntity visit = visits.lock(id);
        if (incoming == null || incoming.safeSegments().isEmpty()) {
            throw new BadRequestException("Choose a transcript with at least one passage");
        }
        var previous = sources.findByVisitIdOrderByCreatedAtAsc(id).stream()
                .filter(s -> s.getSourceType() == SourceType.TRANSCRIPT).findFirst().orElse(null);
        if (previous == null) {
            if (updateChecklist) pipeline.queueAfterUpload(visit);
            return uploadTranscript(id, incoming);
        }
        var original = sourceResponse(previous);
        var segments = new ArrayList<>(original.transcript().safeSegments());
        int offset = segments.size() - incoming.segments().size();
        if (offset >= 0 && segments.subList(offset, segments.size()).equals(incoming.segments())) return original;
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        segments.addAll(incoming.segments());
        return uploadTranscript(id, new TranscriptDocument(original.transcript().meetingName(), segments));
    }

    @Transactional
    public VisitSourceResponse uploadTranscript(UUID id, TranscriptDocument document) {
        visits.lock(id);
        if (document == null || document.segments() == null || document.segments().stream().anyMatch(segment ->
                segment == null || segment.speaker() == null || segment.text() == null || !Double.isFinite(segment.timeSeconds())
                        || segment.timeSeconds() < 0)) {
            throw new BadRequestException("Transcript needs segments with a speaker, text, and nonnegative timeSeconds");
        }
        String serialized = json.write(document);
        sources.deleteByVisitIdAndSourceType(id, SourceType.TRANSCRIPT);
        var source = source(id, SourceType.TRANSCRIPT, "transcript.json", "application/json",
                serialized.getBytes(StandardCharsets.UTF_8));
        source.setRawContentJson(serialized);
        return sourceResponse(sources.save(source));
    }

    @Transactional
    public VisitSourceResponse uploadAudio(UUID id, String filename, String mime, byte[] bytes, boolean immediate,
                                          UUID contextPhotoId, String transcript, boolean updateChecklist) {
        VisitEntity visit = visits.lock(id);
        if (bytes.length == 0) throw new BadRequestException("Upload a nonempty voice note");
        String name = "extra/" + VisitFiles.requireFilename(filename);
        String type = mime == null ? "application/octet-stream" : mime;
        if (!type.matches("(audio|video|application)/[a-zA-Z0-9.+-]{1,115}")) {
            throw new BadRequestException("Invalid audio content type");
        }
        requireUniqueSource(id, name);
        var audio = source(id, SourceType.AUDIO_VOICE_NOTE, name, type, bytes);
        audio.setPhotoContext(photoFilename(id, contextPhotoId));
        if (transcript != null && !transcript.isBlank()) {
            if (transcript.length() > 100_000) throw new BadRequestException("Recording transcript is too long");
            audio.setExtractedText(transcript);
        }
        String key = id + "/audio/" + UUID.randomUUID();
        files.store(key, bytes, type);
        audio.setStorageKey(key);
        if (immediate && audio.getExtractedText() == null) {
            audio.setExtractedText(execution.transcribeVoiceNote(id, bytes, filename, type));
        }
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        photoReferences.resolve(audio);
        return sourceResponse(sources.save(audio));
    }

    @Transactional
    public VisitSourceResponse uploadDocument(UUID id, String filename, String text) {
        return uploadDocument(id, filename, text, null, false);
    }

    private String photoFilename(UUID visitId, UUID photoId) {
        if (photoId == null) return null;
        return photos.findByIdAndVisitId(photoId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Visit photo not found")).getFilename();
    }

    @Transactional
    public VisitSourceResponse uploadDocument(UUID id, String filename, String text, UUID photoId, boolean updateChecklist) {
        VisitEntity visit = visits.lock(id);
        String name = "extra/" + VisitFiles.requireFilename(filename);
        if (text == null || text.isBlank()) throw new BadRequestException("The document is empty");
        requireUniqueSource(id, name);
        var source = source(id, SourceType.EXTRA_DOCUMENT, name, "text/plain", text.getBytes(StandardCharsets.UTF_8));
        source.setPhotoFilename(photoFilename(id, photoId));
        source.setExtractedText(text);
        if (updateChecklist) pipeline.queueAfterUpload(visit);
        return sourceResponse(sources.save(source));
    }

    public List<VisitSourceResponse> listSources(UUID id) {
        visits.require(id);
        return sources.findByVisitIdOrderByCreatedAtAsc(id).stream().map(this::sourceResponse).toList();
    }

    private void requireUniqueSource(UUID id, String name) {
        if (sources.findByVisitIdOrderByCreatedAtAsc(id).stream().anyMatch(source -> name.equals(source.getFilename()))) {
            throw new ConflictException("A visit source already uses this filename");
        }
    }

    private VisitSourceEntity source(UUID id, SourceType type, String filename, String mime, byte[] bytes) {
        var source = new VisitSourceEntity();
        source.setVisitId(id);
        source.setSourceType(type);
        source.setFilename(filename);
        source.setContentType(mime);
        source.setSha256(images.sha256(bytes));
        return source;
    }

    private VisitSourceResponse sourceResponse(VisitSourceEntity source) {
        return VisitSourceResponse.from(source, json.read(source.getRawContentJson(), TranscriptDocument.class));
    }
}
