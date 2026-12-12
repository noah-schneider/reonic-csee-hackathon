package de.pitpath.sitevisit.customerchat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.customer-chat.*}. agent: auto (model service when configured, otherwise rules),
 * openai or rules. replyDelaySeconds waits for more customer messages before answering;
 * 0 answers immediately. demoEnabled serves the simulated customer phone at /demo/whatsapp.
 */
@ConfigurationProperties(prefix = "app.customer-chat")
public record CustomerChatProperties(
        @DefaultValue("auto") String agent,
        @DefaultValue("4") int replyDelaySeconds,
        @DefaultValue("true") boolean demoEnabled
) {}
