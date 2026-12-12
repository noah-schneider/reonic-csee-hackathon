package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.VisitFloorPlanEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VisitFloorPlanRepository extends JpaRepository<VisitFloorPlanEntity, UUID> {
    List<VisitFloorPlanEntity> findByVisitIdOrderByCreatedAtAsc(UUID visitId);
    Optional<VisitFloorPlanEntity> findByIdAndVisitId(UUID id, UUID visitId);
    Optional<VisitFloorPlanEntity> findFirstByVisitIdAndSha256(UUID visitId, String sha256);
}
