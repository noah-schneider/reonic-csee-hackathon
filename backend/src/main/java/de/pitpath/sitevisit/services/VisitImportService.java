package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.config.AppProperties;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.pipeline.PipelineModels.ExtraDocument;
import de.pitpath.sitevisit.requests.FolderImportRequest;
import de.pitpath.sitevisit.requests.VisitRequest;
import de.pitpath.sitevisit.responses.VisitResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VisitImportService {
    private final AppProperties properties;
    private final VisitInputFolder inputFolders;
    private final VisitService visits;
    private final VisitPhotoService photos;
    private final VisitSourceService sources;

    @Transactional
    public VisitResponse importFolder(FolderImportRequest request) {
        try {
            Path root = Path.of(properties.visitImportDir()).toRealPath();
            Path supplied = Path.of(request.folder());
            if (!supplied.isAbsolute()) supplied = root.resolve(supplied);
            Path folder = supplied.normalize();
            if (!folder.startsWith(root) || folder.equals(root)) throw new BadRequestException("Folder must be inside the visit import directory");
            if (!folder.getFileName().toString().equals("input")) folder = folder.resolve("input");
            for (Path component : root.relativize(folder)) {
                root = root.resolve(component);
                if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new BadRequestException("Visit input folder not found");
            }
            VisitInputFolder.Input input = inputFolders.read(folder);
            VisitRequest visitRequest = request.visit();
            if (visitRequest == null) {
                String title = input.transcript() == null ? null : input.transcript().meetingName();
                if (title == null || title.isBlank()) title = "Site visit";
                visitRequest = new VisitRequest(title.substring(0, Math.min(title.length(), 255)), null, null, null, null, null, null);
            }
            VisitResponse visit = visits.create(visitRequest);
            if (input.transcript() != null) sources.uploadTranscript(visit.id(), input.transcript());
            for (VisitInputFolder.PhotoFile photo : input.photos()) {
                photos.uploadPhoto(visit.id(), photo.filename(), photo.contentType(), photo.bytes(), false);
            }
            for (ExtraDocument doc : input.extraDocuments()) {
                sources.uploadDocument(visit.id(), doc.filename().substring("extra/".length()), doc.text());
            }
            return visit;
        } catch (IOException | java.nio.file.InvalidPathException e) {
            throw new BadRequestException("Could not read the visit input folder");
        }
    }
}
