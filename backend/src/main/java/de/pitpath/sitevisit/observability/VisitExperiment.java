package de.pitpath.sitevisit.observability;

import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import java.util.*;

/** Pinned by the Docker launcher. Neither reference answers nor visit content belong here. */
record VisitExperiment(String id, String name, String datasetId, Map<String, String> metadata,
                       Map<String, Item> items) {
    record Item(String id, String version, String split, String sha256) {}

    Item attach(String session, List<String> tags, String rootId, Map<String, Object> attributes) {
        if (!name.equals(session) || tags.size() != 2 || !items.containsKey(tags.getLast())) {
            throw new IllegalArgumentException("Unregistered experiment visit");
        }
        Item item = items.get(tags.getLast());
        attributes.put("langfuse.experiment.id", id);
        attributes.put("langfuse.experiment.name", name);
        attributes.put("langfuse.experiment.dataset.id", datasetId);
        attributes.put("langfuse.experiment.item.id", item.id());
        attributes.put("langfuse.experiment.item.version", item.version());
        attributes.put("langfuse.experiment.item.root_observation_id", rootId);
        metadata.forEach((key, value) -> attributes.put("langfuse.experiment.metadata." + key, value));
        return item;
    }

    static Map<String, Object> output(Checklist template, FilledChecklist filled) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (var block : template.blocks()) {
            for (var segment : block.segments()) {
                for (var question : segment.items()) {
                    FilledItem answer = filled.items().get(question.id());
                    if (answer == null || !question.isFillable()) continue;
                    Map<String, Object> safe = new LinkedHashMap<>();
                    safe.put("status", answer.status().wire());
                    safe.put("evidenceCount", answer.evidence() == null ? 0 : answer.evidence().size());
                    if (Set.of("Radio", "Checkbox").contains(question.type())) {
                        Object value = answer.value();
                        Collection<?> choices = value instanceof Collection<?> list ? list : Collections.singleton(value);
                        safe.put("optionIds", question.safeParts().stream()
                                .filter(p -> choices.contains(p.id()) || (p.text() != null && choices.contains(p.text())))
                                .map(ChecklistPart::id).toList());
                    }
                    fields.put(question.id(), safe);
                }
            }
        }
        return Map.of("fields", fields);
    }
}
