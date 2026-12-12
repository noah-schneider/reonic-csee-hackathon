package de.pitpath.sitevisit.customerchat;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Back-office access to the private funding answers, e.g. to prepare a KfW application draft.
 * Deliberately not exposed by any HTTP endpoint and never used by consultant-facing code.
 */
@Service
public class FundingBackOfficeService {
    private final CustomerFundingAnswersRepository answers;

    public FundingBackOfficeService(CustomerFundingAnswersRepository answers) {
        this.answers = answers;
    }

    @Transactional(readOnly = true)
    public Optional<CustomerFundingAnswersEntity> answersFor(UUID conversationId) {
        return answers.findByConversationId(conversationId);
    }
}
