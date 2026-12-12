package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "item_overrides")
public class ItemOverrideEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Column(name = "item_id", nullable = false, length = 128)
    private String itemId;

    @Column(name = "original_item_json", columnDefinition = "TEXT")
    private String originalItemJson;

    @Column(name = "voice_turn")
    private UUID voiceTurn;

    @Column(name = "value_json", columnDefinition = "TEXT")
    private String valueJson;

    @Column(name = "status", length = 32)
    private String status;

    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    @Column(name = "locked", nullable = false)
    private boolean locked = true;

    @Column(name = "evidence_json", columnDefinition = "TEXT")
    private String evidenceJson;
}
