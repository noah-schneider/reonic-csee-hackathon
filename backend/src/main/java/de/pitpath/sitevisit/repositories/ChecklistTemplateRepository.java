package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChecklistTemplateRepository extends JpaRepository<ChecklistTemplateEntity, UUID> {
    Optional<ChecklistTemplateEntity> findFirstByIsDefaultTrueOrderByCreatedAtAsc();
}
