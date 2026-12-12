package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.Evidence;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.enums.SourceType;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptDocument;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.repositories.VisitPhotoRepository;
import de.pitpath.sitevisit.repositories.VisitSourceRepository;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OperatorEvidence {
    private final VisitPhotoRepository photos;
    private final VisitSourceRepository sources;
    private final VisitJson json;

    void validate(UUID id, ChecklistItem item, FilledItem value) {
        List<Evidence> evidence = value.evidence() == null ? List.of() : value.evidence();
        if (!"Image".equals(item.type()) && evidence.isEmpty()) return;
        Set<String> filenames = new HashSet<>();
        photos.findByVisitIdOrderByFilenameAsc(id).forEach(photo -> filenames.add(photo.getFilename()));
        if ("Image".equals(item.type()) && value.value() instanceof Map<?, ?> slots) {
            for (Object files : slots.values()) {
                if (!(files instanceof Collection<?> names) || names.stream().anyMatch(file -> !filenames.contains(file))) {
                    throw new BadRequestException("An image slot may only cite uploaded visit photos");
                }
            }
        }
        List<VisitSourceEntity> visitSources = evidence.isEmpty() ? List.of() : sources.findByVisitIdOrderByCreatedAtAsc(id);
        for (Evidence citation : evidence) {
            if ("photo".equals(citation.type()) && filenames.contains(citation.file())) continue;
            if ("transcript".equals(citation.type()) && citation.quote() != null && !citation.quote().isBlank()
                    && visitSources.stream().anyMatch(source -> containsQuote(source, citation))) continue;
            throw new BadRequestException("An evidence citation does not match an uploaded visit source");
        }
    }

    private boolean containsQuote(VisitSourceEntity source, Evidence citation) {
        if (citation.file() != null) {
            return source.getFilename().equals(citation.file()) && source.getExtractedText() != null
                    && source.getExtractedText().contains(citation.quote());
        }
        if (source.getSourceType() != SourceType.TRANSCRIPT || citation.segment() == null) return false;
        List<TranscriptSegment> segments = json.read(source.getRawContentJson(), TranscriptDocument.class).safeSegments();
        int i = citation.segment();
        return i >= 0 && i < segments.size() && segments.get(i).text().contains(citation.quote());
    }
}
