package de.pitpath.sitevisit.customerchat.channel;

/** Outbound transport for customer WhatsApp messages. Inbound messages arrive via a webhook or the demo page. */
public interface WhatsAppChannel {

    /** "simulated" or "meta". Stored on each conversation. */
    String name();

    /** True when no real message leaves the server (demo page only). */
    boolean simulated();

    /** Sends a text and returns the provider's message id. Throws on delivery failure. */
    String send(String toPhone, String text);

    /** Downloads inbound media by provider id. Only real channels support this. */
    default Media download(String mediaId) {
        throw new UnsupportedOperationException("Media download is not supported by " + name());
    }

    record Media(String contentType, byte[] bytes) {}
}
