package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.ai.OpenAiClient.ImagePayload;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.util.*;
import lombok.extern.slf4j.Slf4j;

/** Always carry the explicit index or filename of each attachment, even for partial rolls. */
@Slf4j
final class ReviewPhotos {
    private static final int MAX_IMAGES = 16;
    private static final int MAX_BYTES = 24 * 1024 * 1024;

    private ReviewPhotos() {}

    static Set<String> cited(Collection<FilledItem> answers) {
        Set<String> files = new LinkedHashSet<>();
        for (var answer : answers) {
            if (answer.status() != FillStatus.CONFLICT || answer.evidence() == null) continue;
            for (var ref : answer.evidence()) if ("photo".equals(ref.type())) files.add(ref.file());
        }
        return files;
    }

    static List<ImagePayload> load(List<PhotoInput> inputs, List<PhotoObservation> photos,
                                   Set<String> priority, boolean onlyCited) {
        Map<String, PhotoInput> files = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (var input : inputs) {
            if (files.put(input.filename(), input) != null) ambiguous.add(input.filename());
        }
        List<ImagePayload> result = new ArrayList<>();
        int remaining = MAX_BYTES;
        var ordered = photos.stream().filter(p -> p.usable() && !p.distractor() && p.duplicateOf() == null)
                .filter(p -> !onlyCited || priority.contains(p.filename()))
                .sorted(Comparator.comparing(p -> !priority.contains(p.filename()))).toList();
        for (var photo : ordered) {
            if (result.size() >= MAX_IMAGES || remaining == 0) break;
            var input = files.get(photo.filename());
            if (input == null || ambiguous.contains(photo.filename()) || input.sha256() == null
                    || !input.sha256().equals(photo.sha256())) continue;
            try {
                byte[] bytes = input.bytesLoader().get();
                if (bytes == null || bytes.length == 0 || bytes.length > remaining) continue;
                result.add(new ImagePayload(input.filename(), input.contentType(), bytes));
                remaining -= bytes.length;
            } catch (RuntimeException e) {
                log.warn("Cannot load an original for visual review ({})", e.getClass().getSimpleName());
            }
        }
        return List.copyOf(result);
    }
}
