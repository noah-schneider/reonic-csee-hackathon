package de.pitpath.sitevisit.customerchat;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerConversationRepository extends JpaRepository<CustomerConversationEntity, UUID> {
    Optional<CustomerConversationEntity> findFirstByVisitIdOrderByCreatedAtDesc(UUID visitId);
    List<CustomerConversationEntity> findByVisitIdOrderByCreatedAtDesc(UUID visitId);
    List<CustomerConversationEntity> findByVisitIdAndStatusIn(UUID visitId, Collection<ConversationStatus> statuses);
    Optional<CustomerConversationEntity> findFirstByCustomerPhoneAndStatusInOrderByCreatedAtDesc(String phone, Collection<ConversationStatus> statuses);
    Optional<CustomerConversationEntity> findByIdAndVisitId(UUID id, UUID visitId);
}
