package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "checklist_templates")
public class ChecklistTemplateEntity extends BaseEntity {

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "parent_type", nullable = false, length = 64)
    private String parentType;

    @Column(name = "is_default", nullable = false)
    private boolean isDefault;

    @Column(name = "template_json", nullable = false, columnDefinition = "TEXT")
    private String templateJson;
}
