package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * Demo tool: a page that plays the customer's phone, so a presenter can type replies and attach
 * photos. Only for the simulated channel. Not a customer page.
 */
@RestController
@RequestMapping("/demo/whatsapp/{conversationId}")
@Tag(name = "Demo: simulated customer WhatsApp")
public class DemoWhatsAppController {
    private final CustomerChatService chats;
    private final CustomerChatProperties properties;
    private final String page;

    public DemoWhatsAppController(CustomerChatService chats, CustomerChatProperties properties) throws IOException {
        this.chats = chats;
        this.properties = properties;
        try (InputStream in = getClass().getResourceAsStream("/customerchat/demo-whatsapp.html")) {
            this.page = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @GetMapping(produces = MediaType.TEXT_HTML_VALUE)
    @Operation(summary = "Demo page simulating the customer's WhatsApp")
    public ResponseEntity<String> page(@PathVariable UUID conversationId) {
        enabled();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.TEXT_HTML)
                .header("X-Robots-Tag", "noindex").body(page);
    }

    @GetMapping("/messages")
    public CustomerChatService.PhoneView messages(@PathVariable UUID conversationId) {
        enabled();
        return chats.phone(conversationId);
    }

    @PostMapping(value = "/messages", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> send(@PathVariable UUID conversationId, @RequestParam(required = false) String text,
                                    @RequestPart(name = "files", required = false) List<MultipartFile> files) throws IOException {
        enabled();
        List<CustomerChatService.IncomingPhoto> photos = new ArrayList<>();
        if (files != null) {
            if (files.size() > 5) throw new BadRequestException("Attach up to five photos");
            for (MultipartFile file : files) {
                if (file.isEmpty()) continue;
                photos.add(new CustomerChatService.IncomingPhoto(file.getOriginalFilename(), file.getContentType(), file.getBytes()));
            }
        }
        UUID id = chats.receive(conversationId, text, photos, null);
        return Map.of("id", id == null ? "" : id.toString());
    }

    private void enabled() {
        if (!properties.demoEnabled()) throw new ResourceNotFoundException("Demo disabled");
    }
}
