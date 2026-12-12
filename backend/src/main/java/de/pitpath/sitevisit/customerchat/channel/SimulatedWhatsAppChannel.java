package de.pitpath.sitevisit.customerchat.channel;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Default channel: messages stay on the server and appear on the demo page. */
@Component
@ConditionalOnProperty(name = "app.whatsapp.mode", havingValue = "simulated", matchIfMissing = true)
public class SimulatedWhatsAppChannel implements WhatsAppChannel {

    @Override
    public String name() {
        return "simulated";
    }

    @Override
    public boolean simulated() {
        return true;
    }

    @Override
    public String send(String toPhone, String text) {
        return "sim-" + UUID.randomUUID();
    }
}
