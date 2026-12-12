package de.pitpath.sitevisit.handover;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HandoverShareRepository extends JpaRepository<HandoverShareEntity, UUID> {
    Optional<HandoverShareEntity> findByToken(String token);
    List<HandoverShareEntity> findByVisitIdAndRevokedAtIsNull(UUID visitId);
    Optional<HandoverShareEntity> findFirstByVisitIdAndRevokedAtIsNullOrderByCreatedAtDesc(UUID visitId);
}
