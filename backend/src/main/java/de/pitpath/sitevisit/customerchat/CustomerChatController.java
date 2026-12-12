package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.customerchat.CustomerChatApi.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Consultant API (also for the voice assistant). Funding answers are never part of these responses. */
@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}/customer-chat")
@Tag(name = "Customer WhatsApp chat")
public class CustomerChatController {
    private final CustomerChatService chats;

    public CustomerChatController(CustomerChatService chats) {
        this.chats = chats;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Draft the first WhatsApp message for selected open points (nothing is sent)")
    public View draft(@PathVariable UUID visitId, @Valid @RequestBody DraftRequest request) {
        return chats.draft(visitId, request);
    }

    @GetMapping
    @Operation(summary = "Latest customer chat of the visit (204 when there is none)")
    public ResponseEntity<View> latest(@PathVariable UUID visitId) {
        return chats.latest(visitId).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/{conversationId}")
    @Operation(summary = "Customer chat status, topics and redacted messages")
    public View get(@PathVariable UUID visitId, @PathVariable UUID conversationId) {
        return chats.get(visitId, conversationId);
    }

    @PostMapping("/{conversationId}/approve")
    @Operation(summary = "Approve and send the first message; the assistant then replies on its own")
    public View approve(@PathVariable UUID visitId, @PathVariable UUID conversationId,
                        @Valid @RequestBody(required = false) ApproveRequest request) {
        return chats.approve(visitId, conversationId, request);
    }

    @PostMapping("/{conversationId}/close")
    @Operation(summary = "Discard a draft, or stop the chat and hand over the answers received so far")
    public View close(@PathVariable UUID visitId, @PathVariable UUID conversationId) {
        return chats.close(visitId, conversationId);
    }
}
