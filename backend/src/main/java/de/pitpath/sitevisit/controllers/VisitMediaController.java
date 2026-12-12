package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.requests.ExtraDocumentRequest;
import de.pitpath.sitevisit.requests.PhotoMarksRequest;
import de.pitpath.sitevisit.requests.PhotoReviewRequest;
import de.pitpath.sitevisit.responses.VisitPhotoResponse;
import de.pitpath.sitevisit.responses.VisitSourceResponse;
import de.pitpath.sitevisit.responses.PhotoUsageResponse;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import de.pitpath.sitevisit.services.PhotoRemovalService;
import de.pitpath.sitevisit.services.VisitPhotoService;
import de.pitpath.sitevisit.services.VisitSourceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.IOException;
import de.pitpath.sitevisit.services.DocumentText;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}")
@RequiredArgsConstructor
@Tag(name = "Visit evidence")
public class VisitMediaController {

    private final VisitPhotoService photos;
    private final PhotoRemovalService removal;
    private final VisitSourceService sources;

    @GetMapping("/photos")
    @Operation(summary = "List uploaded photos and their observations")
    public List<VisitPhotoResponse> listPhotos(@PathVariable UUID visitId) {
        return photos.listPhotos(visitId);
    }

    @PostMapping(value = "/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload a visit photo")
    public VisitPhotoResponse uploadPhoto(@PathVariable UUID visitId, @RequestPart MultipartFile file,
                                          @RequestParam(required = false) String sourceFilename,
                                          @RequestParam(defaultValue = "false") boolean updateChecklist) throws IOException {
        return photos.uploadPhoto(visitId, file.getOriginalFilename(), file.getContentType(), file.getBytes(),
                updateChecklist, sourceFilename);
    }

    @GetMapping("/photos/{photoId}/usage")
    @Operation(summary = "Review where a visit photo is used before removing it")
    public PhotoUsageResponse usage(@PathVariable UUID visitId, @PathVariable UUID photoId) {
        return removal.usage(visitId, photoId);
    }

    @DeleteMapping("/photos/{photoId}")
    @Operation(summary = "Remove an unused photo or explicitly move its links before removal")
    public VisitChecklistResponse removePhoto(@PathVariable UUID visitId, @PathVariable UUID photoId,
                                               @RequestParam String version,
                                               @RequestParam(required = false) UUID replacementId) {
        return removal.remove(visitId, photoId, version, replacementId);
    }

    @PutMapping("/photos/{photoId}/marks")
    @Operation(summary = "Save rectangles and freehand outlines without modifying the photo")
    public VisitPhotoResponse markPhoto(@PathVariable UUID visitId, @PathVariable UUID photoId,
                                        @Valid @RequestBody PhotoMarksRequest request) {
        return photos.saveMarks(visitId, photoId, request);
    }

    @PostMapping("/photos/{photoId}/quality")
    @Operation(summary = "Retry a missing upload check using the stored original")
    public VisitPhotoResponse retryQuality(@PathVariable UUID visitId, @PathVariable UUID photoId) {
        return photos.retryQuality(visitId, photoId);
    }

    @PatchMapping("/photos/{photoId}")
    @Operation(summary = "Keep a photo despite its quality warning, or show the warning again")
    public VisitPhotoResponse reviewPhoto(@PathVariable UUID visitId, @PathVariable UUID photoId,
                                          @Valid @RequestBody PhotoReviewRequest request) {
        return photos.reviewPhoto(visitId, photoId, request.qualityAccepted());
    }

    @GetMapping("/photos/{photoId}/content")
    @Operation(summary = "Get original or thumbnail photo bytes")
    public ResponseEntity<byte[]> photoContent(@PathVariable UUID visitId, @PathVariable UUID photoId,
                                               @RequestParam(defaultValue = "original") String variant,
                                               WebRequest request) {
        VisitPhotoService.PhotoContent photo = photos.photoContent(visitId, photoId, variant);
        if (request.checkNotModified(photo.sha256())) return null;
        return ResponseEntity.ok().eTag(photo.sha256()).contentType(MediaType.parseMediaType(photo.contentType()))
                .header("X-Content-Type-Options", "nosniff")
                .cacheControl(CacheControl.noCache().cachePrivate()).body(photos.readPhoto(photo));
    }

    @GetMapping("/sources")
    @Operation(summary = "Get the transcript and written visit evidence")
    public List<VisitSourceResponse> sources(@PathVariable UUID visitId) {
        return sources.listSources(visitId);
    }

    @PostMapping("/transcript")
    @Operation(summary = "Append transcript passages without changing earlier evidence indices")
    public VisitSourceResponse appendTranscript(@PathVariable UUID visitId, @RequestBody TranscriptDocument document,
                                                @RequestParam(defaultValue = "false") boolean updateChecklist) {
        return sources.appendTranscript(visitId, document, updateChecklist);
    }

    @PutMapping("/transcript")
    @Operation(summary = "Replace the visit transcript")
    public VisitSourceResponse transcript(@PathVariable UUID visitId, @RequestBody TranscriptDocument document) {
        return sources.uploadTranscript(visitId, document);
    }

    @PostMapping(value = "/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload a voice note with optional immediate transcription")
    public VisitSourceResponse audio(@PathVariable UUID visitId, @RequestPart MultipartFile file,
                                    @RequestParam(defaultValue = "false") boolean transcribe,
                                    @RequestParam(required = false) UUID contextPhotoId,
                                    @RequestParam(required = false) String transcript,
                                     @RequestParam(defaultValue = "false") boolean updateChecklist) throws IOException {
        return sources.uploadAudio(visitId, file.getOriginalFilename(), file.getContentType(), file.getBytes(),
                transcribe, contextPhotoId, transcript, updateChecklist);
    }

    @PostMapping(value = "/documents", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a written source to a visit")
    public VisitSourceResponse document(@PathVariable UUID visitId, @Valid @RequestBody ExtraDocumentRequest request) {
        return sources.uploadDocument(visitId, request.filename(), request.text());
    }

    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload a text PDF or UTF-8 written source")
    public VisitSourceResponse uploadDocument(@PathVariable UUID visitId, @RequestPart MultipartFile file,
                                              @RequestParam(required = false) UUID photoId,
                                              @RequestParam(defaultValue = "false") boolean updateChecklist) throws IOException {
        return sources.uploadDocument(visitId, file.getOriginalFilename(), DocumentText.read(file), photoId, updateChecklist);
    }
}
