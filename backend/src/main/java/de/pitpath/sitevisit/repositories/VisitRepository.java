package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface VisitRepository extends JpaRepository<VisitEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from VisitEntity v where v.id = :id")
    Optional<VisitEntity> findForUpdate(@Param("id") UUID id);

    default VisitEntity require(UUID id) {
        return findById(id).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
    }

    default VisitEntity lock(UUID id) {
        return findForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Visit not found"));
    }

    List<VisitEntity> findByPracticeDayOrderByCreatedAtDesc(UUID practiceDay);
}
