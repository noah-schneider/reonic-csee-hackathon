package de.pitpath.sitevisit.customerchat.agent;

import de.pitpath.sitevisit.customerchat.TopicState;
import java.util.List;

/**
 * Reads the customer's latest WhatsApp replies and maps them to the selected topics.
 * Implementations return structured data only. The service composes and validates every
 * outgoing message, so an agent can never send free text to the customer.
 */
public interface CustomerChatAgent {

    String name();

    AgentTurn interpret(AgentInput input);

    record PhotoInfo(String filename, boolean dark, boolean blurry) {
        public boolean unusable() {
            return dark || blurry;
        }
    }

    record InboundPiece(String text, List<PhotoInfo> photos) {
        public InboundPiece {
            photos = photos == null ? List.of() : List.copyOf(photos);
        }
    }

    record AgentInput(boolean german, List<TopicState> topics, List<InboundPiece> pieces, int followUpRound, int maxRounds) {}

    /** status is "answered" or "unclear". quote must be verbatim customer text. */
    record TopicUpdate(String topicId, String status, String answer, String quote, List<String> photos, String reason) {
        public TopicUpdate {
            photos = photos == null ? List.of() : List.copyOf(photos);
        }
    }

    record Ask(String topicId, String question) {}

    record AgentTurn(List<TopicUpdate> updates, List<Ask> asks) {
        public AgentTurn {
            updates = updates == null ? List.of() : List.copyOf(updates);
            asks = asks == null ? List.of() : List.copyOf(asks);
        }
    }
}
