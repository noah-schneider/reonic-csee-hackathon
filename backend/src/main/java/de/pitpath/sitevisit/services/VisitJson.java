package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import de.pitpath.sitevisit.enums.FillStatus;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class VisitJson {

    private final ObjectMapper mapper;

    public String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize visit data", e);
        }
    }

    public <T> T read(String value, Class<T> type) {
        if (value == null) return null;
        try {
            return mapper.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read stored visit data", e);
        }
    }

    public String writeObservation(PhotoObservation observation, String version) {
        ObjectNode stored = mapper.valueToTree(observation);
        stored.put("analysisVersion", version);
        return write(stored);
    }

    // Old observations can still be displayed, but must be recomputed before reuse.
    public PhotoObservation reusableObservation(String value, String version) {
        if (value == null) return null;
        ObjectNode stored = read(value, ObjectNode.class);
        if (!version.equals(stored.path("analysisVersion").asText())) return null;
        return mapper.convertValue(stored, PhotoObservation.class);
    }

    public FilledChecklist filled(String value) {
        return value == null ? new FilledChecklist(Map.of(), List.of()) : read(value, FilledChecklist.class);
    }

    public FilledItem override(ItemOverrideEntity entity) {
        try {
            List<Evidence> evidence = entity.getEvidenceJson() == null ? null
                    : mapper.readValue(entity.getEvidenceJson(), new TypeReference<List<Evidence>>() {});
            return new FilledItem(read(entity.getValueJson(), Object.class), FillStatus.fromWire(entity.getStatus()),
                    null, evidence, entity.getNote());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read stored operator evidence", e);
        }
    }
}
