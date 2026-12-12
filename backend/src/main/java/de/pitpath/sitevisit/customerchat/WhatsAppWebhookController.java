package de.pitpath.sitevisit.customerchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.customerchat.channel.MetaCloudWhatsAppChannel;
import de.pitpath.sitevisit.customerchat.channel.WhatsAppChannel;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Inbound webhook for the WhatsApp Cloud API. Only active with APP_WHATSAPP_MODE=meta. */
@RestController
@RequestMapping("/webhooks/whatsapp")
@ConditionalOnProperty(name = "app.whatsapp.mode", havingValue = "meta")
public class WhatsAppWebhookController {
    private static final Logger log = LoggerFactory.getLogger(WhatsAppWebhookController.class);
    private static final List<ConversationStatus> OPEN =
            List.of(ConversationStatus.ACTIVE, ConversationStatus.FUNDING, ConversationStatus.COMPLETED);

    private final MetaCloudWhatsAppChannel channel;
    private final CustomerConversationRepository conversations;
    private final CustomerChatService chats;
    private final ObjectMapper json;

    public WhatsAppWebhookController(MetaCloudWhatsAppChannel channel, CustomerConversationRepository conversations,
                                     CustomerChatService chats, ObjectMapper json) {
        this.channel = channel;
        this.conversations = conversations;
        this.chats = chats;
        this.json = json;
    }

    @GetMapping
    public ResponseEntity<String> verify(@RequestParam("hub.mode") String mode, @RequestParam("hub.verify_token") String token,
                                         @RequestParam("hub.challenge") String challenge) {
        if ("subscribe".equals(mode) && channel.verifyToken(token)) return ResponseEntity.ok(challenge);
        return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    @PostMapping
    public ResponseEntity<Void> receive(@RequestBody byte[] body,
                                        @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {
        if (!channel.validSignature(body, signature)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            JsonNode root = json.readTree(body);
            for (JsonNode entry : root.path("entry")) {
                for (JsonNode change : entry.path("changes")) {
                    for (JsonNode message : change.path("value").path("messages")) handle(message);
                }
            }
        } catch (Exception e) {
            // Meta retries non-2xx responses. Log the type only, never the content.
            log.warn("Could not process a WhatsApp webhook: {}", e.getClass().getSimpleName());
        }
        return ResponseEntity.ok().build();
    }

    private void handle(JsonNode message) {
        String from = "+" + message.path("from").asText();
        var conversation = conversations.findFirstByCustomerPhoneAndStatusInOrderByCreatedAtDesc(from, OPEN)
                .or(() -> conversations.findFirstByCustomerPhoneAndStatusInOrderByCreatedAtDesc(from.substring(1), OPEN));
        if (conversation.isEmpty()) return;
        String type = message.path("type").asText();
        String text = switch (type) {
            case "text" -> message.path("text").path("body").asText(null);
            case "image" -> message.path("image").path("caption").asText(null);
            case "interactive" -> message.path("interactive").path("button_reply").path("title").asText(null);
            default -> null;
        };
        List<CustomerChatService.IncomingPhoto> photos = List.of();
        if ("image".equals(type)) {
            WhatsAppChannel.Media media = channel.download(message.path("image").path("id").asText());
            photos = List.of(new CustomerChatService.IncomingPhoto(null, media.contentType(), media.bytes()));
        }
        if (text == null && photos.isEmpty()) return;
        chats.receive(conversation.get().getId(), text, photos, message.path("id").asText(null));
    }
}
