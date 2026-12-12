package de.pitpath.sitevisit.repositories;

import de.pitpath.sitevisit.entities.VisitPhotoEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VisitPhotoRepository extends JpaRepository<VisitPhotoEntity, UUID> {
    List<VisitPhotoEntity> findByVisitIdOrderByFilenameAsc(UUID visitId);
    Optional<VisitPhotoEntity> findByIdAndVisitId(UUID id, UUID visitId);
    Optional<VisitPhotoEntity> findByVisitIdAndFilename(UUID visitId, String filename);
    Optional<VisitPhotoEntity> findFirstByVisitIdAndSha256OrderByCreatedAtAsc(UUID visitId, String sha256);
    long countByVisitId(UUID visitId);
}
