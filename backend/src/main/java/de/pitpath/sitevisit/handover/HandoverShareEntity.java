package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A read-only link to a visit's handover. Anyone holding the token can read it until it is revoked. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "handover_shares")
public class HandoverShareEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Column(name = "token", nullable = false, length = 64)
    private String token;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    public boolean active() {
        return revokedAt == null;
    }
}
