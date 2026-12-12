package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.*;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A WhatsApp message. Inbound funding replies are never stored: their body stays null and
 * only the structured answer goes to {@link CustomerFundingAnswersEntity}.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "customer_chat_messages")
public class CustomerMessageEntity extends BaseEntity {

    public enum Direction { OUTBOUND, INBOUND }

    public enum Kind { QUESTIONS, FOLLOW_UP, THANKS, FUNDING, REPLY }

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 8)
    private Direction direction;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16)
    private Kind kind;

    @Column(name = "body", columnDefinition = "TEXT")
    private String body;

    @Column(name = "funding", nullable = false)
    private boolean funding;

    @Column(name = "photo_filenames", columnDefinition = "TEXT")
    private String photoFilenames;

    @Column(name = "processed", nullable = false)
    private boolean processed;

    @Column(name = "delivery", nullable = false, length = 16)
    private String delivery = "SENT";

    @Column(name = "external_id", length = 128)
    private String externalId;
}
