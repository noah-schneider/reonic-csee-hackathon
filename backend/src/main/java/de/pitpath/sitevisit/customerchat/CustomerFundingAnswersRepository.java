package de.pitpath.sitevisit.customerchat;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Package-private on purpose: funding answers are reachable only through this package. */
interface CustomerFundingAnswersRepository extends JpaRepository<CustomerFundingAnswersEntity, UUID> {
    Optional<CustomerFundingAnswersEntity> findByConversationId(UUID conversationId);
}
