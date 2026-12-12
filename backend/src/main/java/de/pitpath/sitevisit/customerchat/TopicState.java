package de.pitpath.sitevisit.customerchat;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.ArrayList;
import java.util.List;

/** One selected open point and what the customer said about it. {@code quote} is verbatim customer text. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TopicState(
        String id,
        String label,
        String question,
        boolean photo,
        Status status,
        String answer,
        String quote,
        List<String> photos,
        String reason
) {
    public enum Status { ASKED, ANSWERED, UNCLEAR, MISSING, NEEDS_REVIEW }

    public TopicState {
        photos = photos == null ? List.of() : List.copyOf(photos);
    }

    public boolean open() {
        return status == Status.ASKED || status == Status.UNCLEAR;
    }

    /** Usable new photos replace earlier ones, which were rejected (e.g. too dark) or the topic would not be open. */
    public TopicState answered(String answer, String quote, List<String> newPhotos) {
        List<String> kept = newPhotos == null || newPhotos.isEmpty() ? photos : List.copyOf(newPhotos);
        return new TopicState(id, label, question, photo, Status.ANSWERED, answer, quote, kept, null);
    }

    public TopicState unclear(String answer, String quote, List<String> newPhotos, String reason) {
        return new TopicState(id, label, question, photo, Status.UNCLEAR, answer, quote, merge(newPhotos), reason);
    }

    /** Applied when the conversation stops: nothing more will be asked. */
    public TopicState finished() {
        return switch (status) {
            case ASKED -> new TopicState(id, label, question, photo, Status.MISSING, answer, quote, photos,
                    reason == null ? "No answer from the customer" : reason);
            case UNCLEAR -> new TopicState(id, label, question, photo, Status.NEEDS_REVIEW, answer, quote, photos, reason);
            default -> this;
        };
    }

    private List<String> merge(List<String> more) {
        var all = new ArrayList<>(photos);
        if (more != null) more.stream().filter(f -> !all.contains(f)).forEach(all::add);
        return all;
    }
}
