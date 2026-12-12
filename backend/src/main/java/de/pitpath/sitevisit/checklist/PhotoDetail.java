package de.pitpath.sitevisit.checklist;

import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.IndexedItem;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.pipeline.PipelineModels.ProjectFeature;
import de.pitpath.sitevisit.responses.VisitPhotoResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** A specific feature of a photographed structure, separate from the
 * property as a whole. A garage photo alone cannot set the property's type. */
public record PhotoDetail(UUID photoId, String itemId, ProjectFeature kind, String value, String clue,
                          State state, String reviewedAt, UUID version) {
    public enum State { SUGGESTED, CONFIRMED, DISMISSED }

    public PhotoDetail reviewed(String text, State decision) {
        return new PhotoDetail(photoId, itemId, kind, text, clue, decision, Instant.now().toString(), UUID.randomUUID());
    }

    public PhotoDetail movedTo(UUID replacement) {
        return new PhotoDetail(replacement, itemId, kind, value, clue, state, reviewedAt, UUID.randomUUID());
    }

    // Only the server can choose a target. Do not let a model specify an
    // item ID or guess between similarly named fields in a custom template.
    private static ProjectFeature target(ChecklistItem field) {
        if (field.title() == null) return null;
        return switch (field.title().strip().toLowerCase(Locale.ROOT)) {
            case "property type", "gebäudeart" -> "Radio".equals(field.type()) ? ProjectFeature.BUILDING : null;
            case "photos of the roof surfaces", "fotos der dachflächen" ->
                    "Image".equals(field.type()) ? ProjectFeature.ROOF_SHAPE : null;
            case "tile type", "ziegelart" -> "Radio".equals(field.type()) ? ProjectFeature.COVERING : null;
            case "more information about the building", "weitere informationen zum gebäude" ->
                    "Freetext".equals(field.type()) ? ProjectFeature.OBSTACLE : null;
            default -> null;
        };
    }

    public static List<PhotoDetail> forChecklist(Collection<IndexedItem> fields, Set<String> hidden,
                                                 Map<String, FilledItem> answers, List<VisitPhotoResponse> photos,
                                                 List<PhotoDetail> decisions) {
        var targets = new EnumMap<ProjectFeature, List<String>>(ProjectFeature.class);
        for (var entry : fields) {
            var item = entry.item();
            var feature = target(item);
            var answer = answers.get(item.id());
            if (feature == null || hidden.contains(item.id())
                    || (answer != null && answer.status() == FillStatus.NOT_APPLICABLE)) continue;
            targets.computeIfAbsent(feature, k -> new ArrayList<>()).add(item.id());
        }
        var result = new ArrayList<PhotoDetail>();
        for (var photo : photos) {
            var used = EnumSet.noneOf(ProjectFeature.class);
            // Decisions survive a new model result, including one with no suggestions.
            for (var prior : decisions) {
                if (prior.photoId().equals(photo.id()) && used.add(prior.kind())) result.add(prior);
            }
            if (photo.seriesCheck() == null) continue;
            for (var hint : photo.seriesCheck().hints()) {
                var ids = targets.get(hint.kind());
                if (ids == null || ids.size() != 1 || !used.add(hint.kind())) continue;
                String key = photo.id() + "/" + ids.getFirst() + "/" + hint;
                result.add(new PhotoDetail(photo.id(), ids.getFirst(), hint.kind(), hint.value(), hint.clue(),
                        State.SUGGESTED, null, UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8))));
            }
        }
        return List.copyOf(result);
    }
}
