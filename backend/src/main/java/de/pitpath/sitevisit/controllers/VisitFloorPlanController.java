package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.entities.VisitFloorPlanEntity;
import de.pitpath.sitevisit.responses.VisitFloorPlanResponse;
import de.pitpath.sitevisit.services.FloorPlanService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}/floor-plans")
@RequiredArgsConstructor
@Tag(name = "Visit floor plans")
public class VisitFloorPlanController {

    private final FloorPlanService floorPlans;

    @GetMapping
    @Operation(summary = "List the floor plans and sketches of a visit")
    public List<VisitFloorPlanResponse> list(@PathVariable UUID visitId) {
        return floorPlans.list(visitId);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload an SVG, PNG or JPEG floor plan (up to 15 MB). It is not analysed.")
    public VisitFloorPlanResponse upload(@PathVariable UUID visitId, @RequestPart MultipartFile file) throws IOException {
        return floorPlans.upload(visitId, file.getOriginalFilename(), file.getBytes());
    }

    @GetMapping("/{planId}/content")
    @Operation(summary = "Get the original floor plan file")
    public ResponseEntity<byte[]> content(@PathVariable UUID visitId, @PathVariable UUID planId, WebRequest request) {
        VisitFloorPlanEntity plan = floorPlans.get(visitId, planId);
        if (request.checkNotModified(plan.getSha256())) return null;
        return ResponseEntity.ok().eTag(plan.getSha256())
                .contentType(MediaType.parseMediaType(plan.getContentType()))
                .header("X-Content-Type-Options", "nosniff")
                // An SVG opened directly in a browser must not run anything.
                .header("Content-Security-Policy", "default-src 'none'; img-src data:; style-src 'unsafe-inline'; sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(plan.getFilename()).build().toString())
                .cacheControl(CacheControl.noCache().cachePrivate()).body(floorPlans.read(plan));
    }

    @DeleteMapping("/{planId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a floor plan")
    public void delete(@PathVariable UUID visitId, @PathVariable UUID planId) {
        floorPlans.delete(visitId, planId);
    }
}
