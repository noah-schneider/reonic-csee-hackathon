package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.ItemOverrideEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItemOverrideRepository extends JpaRepository<ItemOverrideEntity, UUID> {
    List<ItemOverrideEntity> findByVisitId(UUID visitId);
    Optional<ItemOverrideEntity> findByVisitIdAndItemId(UUID visitId, String itemId);
    void deleteByVisitIdAndItemId(UUID visitId, String itemId);
}
