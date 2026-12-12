package de.pitpath.sitevisit.customerchat.channel;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code app.whatsapp.*}. Mode "simulated" (default) or "meta" (WhatsApp Cloud API).
 * The Meta adapter needs every credential below; they come from environment variables only.
 */
@ConfigurationProperties(prefix = "app.whatsapp")
public record WhatsAppProperties(
        String mode,
        String graphUrl,
        String phoneNumberId,
        String accessToken,
        String appSecret,
        String verifyToken
) {
    public WhatsAppProperties {
        mode = mode == null || mode.isBlank() ? "simulated" : mode;
        graphUrl = graphUrl == null || graphUrl.isBlank() ? "https://graph.facebook.com/v21.0" : graphUrl.replaceAll("/+$", "");
    }

    public boolean metaConfigured() {
        return notBlank(phoneNumberId) && notBlank(accessToken) && notBlank(appSecret) && notBlank(verifyToken);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
