package de.pitpath.sitevisit.upsell;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VisitUpsellRepository extends JpaRepository<VisitUpsellEntity, UUID> {
    List<VisitUpsellEntity> findByVisitId(UUID visitId);
    Optional<VisitUpsellEntity> findByVisitIdAndOfferId(UUID visitId, String offerId);
}
