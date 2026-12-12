package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.handover.HandoverModels.Handover;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The planner's read-only view behind an unguessable link. No login. Unknown tokens get 404, revoked ones 410.
 * Responses are never cached, so revoking takes effect at once.
 */
@RestController
@Tag(name = "Planner handover link")
public class HandoverPublicController {

    private static final String ASSETS = "/handover/assets";
    private static final Map<String, MediaType> ASSET_TYPES = Map.of(
            "Geist.ttf", MediaType.parseMediaType("font/ttf"),
            "Geist-Medium.ttf", MediaType.parseMediaType("font/ttf"),
            "Geist-SemiBold.ttf", MediaType.parseMediaType("font/ttf"),
            "reonic-wordmark.svg", MediaType.parseMediaType("image/svg+xml"));
    private static final String CSP = "default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; "
            + "font-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";

    private final HandoverService handovers;

    public HandoverPublicController(HandoverService handovers) {
        this.handovers = handovers;
    }

    @GetMapping(value = "/handover/{token:[A-Za-z0-9_-]+}", produces = MediaType.TEXT_HTML_VALUE)
    @Operation(summary = "Open the planner handover summary")
    public ResponseEntity<String> page(@PathVariable String token) {
        HandoverService.Resolved resolved = handovers.resolve(token);
        if (resolved.access() != HandoverService.Access.OK) return notAvailable(resolved.access());
        Handover handover = handovers.handover(resolved.visitId());
        return ResponseEntity.ok().headers(privateHeaders()).contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .body(handovers.html(handover, token, ASSETS));
    }

    @GetMapping("/handover/{token:[A-Za-z0-9_-]+}.pdf")
    @Operation(summary = "Download the planner handover as PDF")
    public ResponseEntity<byte[]> pdf(@PathVariable String token,
                                      @RequestParam(defaultValue = "false") boolean download) {
        HandoverService.Resolved resolved = handovers.resolve(token);
        if (resolved.access() != HandoverService.Access.OK) {
            ResponseEntity<String> page = notAvailable(resolved.access());
            return ResponseEntity.status(page.getStatusCode()).headers(page.getHeaders())
                    .body(page.getBody() == null ? new byte[0] : page.getBody().getBytes(StandardCharsets.UTF_8));
        }
        Handover handover = handovers.handover(resolved.visitId());
        HttpHeaders headers = privateHeaders();
        headers.setContentDisposition((download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(filename(handover), StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).contentType(MediaType.APPLICATION_PDF).body(handovers.pdf(handover));
    }

    @GetMapping("/handover/{token:[A-Za-z0-9_-]+}/photos/{photoId}")
    @Operation(summary = "A key photo of the handover, cropped to 3:2")
    public ResponseEntity<byte[]> photo(@PathVariable String token, @PathVariable UUID photoId) {
        HandoverService.Resolved resolved = handovers.resolve(token);
        if (resolved.access() != HandoverService.Access.OK) {
            return ResponseEntity.status(status(resolved.access())).headers(privateHeaders()).build();
        }
        return handovers.sharedPhoto(handovers.handover(resolved.visitId()), photoId)
                .map(bytes -> ResponseEntity.ok().headers(privateHeaders()).contentType(MediaType.IMAGE_JPEG).body(bytes))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).headers(privateHeaders()).build());
    }

    @GetMapping(ASSETS + "/{name}")
    public ResponseEntity<byte[]> asset(@PathVariable String name) {
        MediaType type = ASSET_TYPES.get(name);
        if (type == null) return ResponseEntity.notFound().build();
        String path = name.endsWith(".ttf") ? "/handover/fonts/" + name : "/handover/" + name;
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(7)).cachePublic())
                .header("X-Content-Type-Options", "nosniff").contentType(type).body(HandoverPdf.bytes(path));
    }

    private static HttpHeaders privateHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl(CacheControl.noStore());
        headers.set("X-Robots-Tag", "noindex, nofollow");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", CSP);
        return headers;
    }

    private static HttpStatus status(HandoverService.Access access) {
        return access == HandoverService.Access.REVOKED ? HttpStatus.GONE : HttpStatus.NOT_FOUND;
    }

    private static ResponseEntity<String> notAvailable(HandoverService.Access access) {
        boolean revoked = access == HandoverService.Access.REVOKED;
        String message = revoked
                ? "This handover link was revoked. Ask the consultant for a new link."
                : "This handover link does not exist. Check that you copied the whole link.";
        String html = "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"/>"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/><title>Handover unavailable</title>"
                + "<style>body{margin:0;background:#fdfdfb;color:#1b1d20;font-family:'Helvetica Neue',Arial,sans-serif}"
                + "main{max-width:520px;margin:80px auto;padding:0 16px}h1{font-size:22px;font-weight:600}"
                + "p{color:#52525b;line-height:1.5}</style></head><body><main><h1>Handover unavailable.</h1><p>"
                + HandoverHtml.esc(message) + "</p></main></body></html>";
        return ResponseEntity.status(status(access)).headers(privateHeaders())
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8)).body(html);
    }

    static String filename(Handover handover) {
        String name = handover.header().customerName() == null ? handover.header().title() : handover.header().customerName();
        String ascii = Normalizer.normalize(name == null ? "visit" : name, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^A-Za-z0-9]+", "-").replaceAll("(^-|-$)", "").toLowerCase();
        return "handover-" + (ascii.isEmpty() ? "visit" : ascii) + ".pdf";
    }
}
