package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import de.pitpath.sitevisit.repositories.ItemOverrideRepository;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class VisitChecklistState {

    private final ChecklistEngine engine;
    private final ItemOverrideRepository repository;
    private final VisitJson json;

    public Map<String, FilledItem> locked(UUID visitId) {
        Map<String, FilledItem> result = new LinkedHashMap<>();
        for (ItemOverrideEntity override : repository.findByVisitId(visitId)) {
            if (override.isLocked()) result.put(override.getItemId(), json.override(override));
        }
        return result;
    }

    public FilledChecklist apply(Checklist checklist, FilledChecklist base, Map<String, FilledItem> overrides) {
        Map<String, FilledItem> merged = new LinkedHashMap<>(base.items());
        merged.putAll(overrides);
        FilledChecklist fill = new FilledChecklist(merged, base.flags());
        merged.keySet().removeAll(engine.hiddenItemIds(checklist, fill));
        return new FilledChecklist(Collections.unmodifiableMap(merged), base.flags());
    }
}
