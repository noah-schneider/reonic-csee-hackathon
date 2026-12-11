package de.pitpath.sitevisit.responses;

import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import java.util.UUID;

public record ChecklistTemplateResponse(Summary summary, Checklist checklist) {

    public static ChecklistTemplateResponse from(ChecklistTemplateEntity entity, Checklist checklist) {
        return new ChecklistTemplateResponse(Summary.from(entity), checklist);
    }

    public record Summary(UUID id, String name, String parentType, boolean isDefault) {
        public static Summary from(ChecklistTemplateEntity entity) {
            return new Summary(entity.getId(), entity.getName(), entity.getParentType(), entity.isDefault());
        }
    }
}
