package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.requests.*;
import de.pitpath.sitevisit.responses.VisitResponse;
import de.pitpath.sitevisit.services.VisitService;
import de.pitpath.sitevisit.services.VisitImportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import de.pitpath.sitevisit.enums.Attendance;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AppUrls.VISITS)
@RequiredArgsConstructor
@Tag(name = "Visits")
public class VisitController {

    private final VisitService visits;
    private final VisitImportService imports;

    @GetMapping({"", "/days/{day}"})
    @Operation(summary = "List visits")
    public List<VisitResponse> list(@PathVariable(required = false) UUID day) {
        return visits.list(day);
    }

    @GetMapping("/{visitId}")
    @Operation(summary = "Get a visit")
    public VisitResponse get(@PathVariable UUID visitId) {
        return VisitResponse.from(visits.get(visitId));
    }

    @PostMapping({"", "/days/{day}"})
    @Operation(summary = "Create a visit")
    public ResponseEntity<VisitResponse> create(@Valid @RequestBody VisitRequest request,
                                                @PathVariable(required = false) UUID day) {
        return created(visits.create(request, day));
    }

    @PutMapping("/{visitId}")
    @Operation(summary = "Update visit details")
    public VisitResponse update(@PathVariable UUID visitId, @Valid @RequestBody VisitUpdateRequest request) {
        return visits.update(visitId, request);
    }

    public record AttendanceChange(@NotNull Attendance previous, @NotNull Attendance attendance) {}

    @PutMapping("/{visitId}/attendance")
    @Operation(summary = "Mark attendance or reopen an appointment without deleting visit data")
    public VisitResponse attendance(@PathVariable UUID visitId, @Valid @RequestBody AttendanceChange change) {
        return visits.attendance(visitId, change.previous(), change.attendance());
    }

    @DeleteMapping("/{visitId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a visit and its uploads")
    public void delete(@PathVariable UUID visitId) {
        visits.delete(visitId);
    }

    @PostMapping("/import-folder")
    @Operation(summary = "Import a visit from the configured visit import directory")
    public ResponseEntity<VisitResponse> importFolder(@Valid @RequestBody FolderImportRequest request) {
        return created(imports.importFolder(request));
    }

    private static ResponseEntity<VisitResponse> created(VisitResponse visit) {
        return ResponseEntity.created(URI.create(AppUrls.VISITS + "/" + visit.id())).body(visit);
    }
}
