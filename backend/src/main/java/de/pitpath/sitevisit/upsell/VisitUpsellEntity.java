package de.pitpath.sitevisit.upsell;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** What the consultant did with one additional offer on one visit. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "visit_upsells")
public class VisitUpsellEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Column(name = "offer_id", nullable = false, length = 64)
    private String offerId;

    @Column(name = "mentioned", nullable = false)
    private boolean mentioned;

    /** {@code yes}, {@code no} or null when the customer has not said. */
    @Column(name = "interested", length = 8)
    private String interested;

    @Column(name = "dismissed", nullable = false)
    private boolean dismissed;
}
