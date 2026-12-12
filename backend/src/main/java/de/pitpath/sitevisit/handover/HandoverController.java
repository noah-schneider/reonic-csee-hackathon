package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.constants.AppUrls;
import de.pitpath.sitevisit.handover.HandoverModels.Handover;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** The consultant app's handover API. Share links are read-only and can be revoked at any time. */
@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}/handover")
@Tag(name = "Planner handover")
public class HandoverController {

    public record ShareInfo(String token, Instant createdAt, String url, String pdfUrl) {}

    public record HandoverResponse(Handover handover, ShareInfo share, HandoverShareTexts texts) {}

    private final HandoverService handovers;
    private final String publicUrl;

    public HandoverController(HandoverService handovers, @Value("${app.handover.public-url:${HANDOVER_PUBLIC_URL:}}") String publicUrl) {
        this.handovers = handovers;
        this.publicUrl = publicUrl == null ? "" : publicUrl.strip().replaceAll("/+$", "");
    }

    @GetMapping
    @Operation(summary = "Get the planner handover and its share link, if one exists")
    public HandoverResponse get(@PathVariable UUID visitId, HttpServletRequest request) {
        return response(visitId, handovers.activeShare(visitId).orElse(null), request);
    }

    @PostMapping("/share")
    @Operation(summary = "Create the handover link, or replace it with rotate=true")
    public HandoverResponse share(@PathVariable UUID visitId, @RequestParam(defaultValue = "false") boolean rotate,
                                  HttpServletRequest request) {
        HandoverShareEntity share = rotate ? handovers.rotate(visitId) : handovers.share(visitId);
        return response(visitId, share, request);
    }

    @DeleteMapping("/share")
    @Operation(summary = "Revoke the handover link and return the handover without one")
    public HandoverResponse revoke(@PathVariable UUID visitId, HttpServletRequest request) {
        handovers.revoke(visitId);
        return response(visitId, null, request);
    }

    private HandoverResponse response(UUID visitId, HandoverShareEntity share, HttpServletRequest request) {
        Handover handover = handovers.handover(visitId);
        if (share == null) return new HandoverResponse(handover, null, null);
        String url = base(request) + "/handover/" + share.getToken();
        return new HandoverResponse(handover, new ShareInfo(share.getToken(), share.getCreatedAt(), url, url + ".pdf"),
                HandoverShareTexts.of(handover, url));
    }

    private String base(HttpServletRequest request) {
        if (!publicUrl.isEmpty()) return publicUrl;
        return ServletUriComponentsBuilder.fromContextPath(request).replacePath(request.getContextPath()).replaceQuery(null)
                .build().toUriString().replaceAll("/+$", "");
    }
}
