package de.pitpath.sitevisit.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.langfuse")
public record LangfuseProperties(
        boolean enabled,
        String baseUrl,
        String publicKey,
        String secretKey,
        String environment,
        String release
) {
    public LangfuseProperties {
        baseUrl = PropertyValues.unquote(baseUrl);
        publicKey = PropertyValues.unquote(publicKey);
        secretKey = PropertyValues.unquote(secretKey);
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? "https://cloud.langfuse.com" : baseUrl.replaceAll("/+$", "");
        environment = (environment == null || environment.isBlank()) ? "local" : environment;
        release = (release == null || release.isBlank()) ? "dev" : release;
    }

    public boolean isActive() {
        return enabled
                && publicKey != null && !publicKey.isBlank()
                && secretKey != null && !secretKey.isBlank();
    }
}
