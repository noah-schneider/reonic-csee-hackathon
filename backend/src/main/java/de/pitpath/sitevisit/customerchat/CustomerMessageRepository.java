package de.pitpath.sitevisit.customerchat;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerMessageRepository extends JpaRepository<CustomerMessageEntity, UUID> {
    List<CustomerMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);
    boolean existsByConversationIdAndExternalId(UUID conversationId, String externalId);
}
