package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.PipelineRunEntity;
import de.pitpath.sitevisit.enums.RunStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PipelineRunRepository extends JpaRepository<PipelineRunEntity, UUID> {
    Optional<PipelineRunEntity> findFirstByVisitIdAndStatus(UUID visitId, RunStatus status);
    boolean existsByVisitIdAndStatusIn(UUID visitId, Collection<RunStatus> statuses);
    List<PipelineRunEntity> findByVisitIdOrderByCreatedAtDesc(UUID visitId);
    Optional<PipelineRunEntity> findByIdAndVisitId(UUID id, UUID visitId);
    Optional<PipelineRunEntity> findFirstByVisitIdOrderByCreatedAtDesc(UUID visitId);
}
