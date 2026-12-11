package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.VisitSourceEntity;
import de.pitpath.sitevisit.enums.SourceType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VisitSourceRepository extends JpaRepository<VisitSourceEntity, UUID> {
    List<VisitSourceEntity> findByVisitIdOrderByCreatedAtAsc(UUID visitId);
    List<VisitSourceEntity> findByVisitIdAndSourceTypeOrderByCreatedAtAsc(UUID visitId, SourceType sourceType);
    Optional<VisitSourceEntity> findFirstByVisitIdAndSourceTypeOrderByCreatedAtDesc(UUID visitId, SourceType sourceType);
    void deleteByVisitIdAndSourceType(UUID visitId, SourceType sourceType);
}
