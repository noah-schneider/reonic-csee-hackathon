package de.pitpath.sitevisit.customerchat.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * WhatsApp Cloud API adapter (Meta Graph API). Enabled with {@code APP_WHATSAPP_MODE=meta}
 * plus the credentials documented in backend/README.md. Untested against the live API:
 * no credentials exist for this project yet.
 */
@Component
@ConditionalOnProperty(name = "app.whatsapp.mode", havingValue = "meta")
public class MetaCloudWhatsAppChannel implements WhatsAppChannel {

    private final WhatsAppProperties properties;
    private final RestClient rest;
    private final ObjectMapper json;

    public MetaCloudWhatsAppChannel(WhatsAppProperties properties, ObjectMapper json) {
        if (!properties.metaConfigured()) {
            throw new IllegalStateException("APP_WHATSAPP_MODE=meta needs APP_WHATSAPP_PHONE_NUMBER_ID, "
                    + "APP_WHATSAPP_ACCESS_TOKEN, APP_WHATSAPP_APP_SECRET and APP_WHATSAPP_VERIFY_TOKEN");
        }
        this.properties = properties;
        this.json = json;
        this.rest = RestClient.builder().baseUrl(properties.graphUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken()).build();
    }

    @Override
    public String name() {
        return "meta";
    }

    @Override
    public boolean simulated() {
        return false;
    }

    @Override
    public String send(String toPhone, String text) {
        if (toPhone == null || toPhone.isBlank()) throw new IllegalStateException("The conversation has no customer phone number");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messaging_product", "whatsapp");
        body.put("to", toPhone.replaceAll("[^0-9]", ""));
        body.put("type", "text");
        body.put("text", Map.of("preview_url", false, "body", text));
        JsonNode response = rest.post().uri("/{id}/messages", properties.phoneNumberId())
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        return response == null ? null : response.path("messages").path(0).path("id").asText(null);
    }

    @Override
    public Media download(String mediaId) {
        JsonNode meta = rest.get().uri("/{id}", mediaId).retrieve().body(JsonNode.class);
        if (meta == null || meta.path("url").asText("").isBlank()) throw new IllegalStateException("Media URL missing");
        byte[] bytes = RestClient.create().get().uri(meta.path("url").asText())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken())
                .retrieve().body(byte[].class);
        return new Media(meta.path("mime_type").asText("image/jpeg"), bytes);
    }

    /** Checks Meta's X-Hub-Signature-256 header against the raw request body. */
    public boolean validSignature(byte[] body, String header) {
        if (header == null || !header.startsWith("sha256=")) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.appSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = mac.doFinal(body);
            byte[] given = HexFormat.of().parseHex(header.substring("sha256=".length()));
            return MessageDigest.isEqual(expected, given);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean verifyToken(String token) {
        return properties.verifyToken().equals(token);
    }

    ObjectMapper json() {
        return json;
    }
}
