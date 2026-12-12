package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChecklistTemplateRepository extends JpaRepository<ChecklistTemplateEntity, UUID> {
    List<ChecklistTemplateEntity> findByPracticeDayOrIsDefaultTrueOrderByCreatedAtAscIdAsc(UUID practiceDay);
    Optional<ChecklistTemplateEntity> findFirstByIsDefaultTrueOrderByCreatedAtAsc();
}
