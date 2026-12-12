package de.pitpath.sitevisit.customerchat;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response shapes of the consultant API. Funding answers never appear here. */
public final class CustomerChatApi {
    private CustomerChatApi() {}

    /** topics: item ids from the checklist's followUpQuestions (max 5). language: de (default) or en. */
    public record DraftRequest(
            @Size(max = 5) List<String> topics,
            boolean includeFunding,
            @Pattern(regexp = "de|en") String language,
            @Pattern(regexp = "\\+?[0-9 ()-]{6,24}") String phone,
            @Min(1000) @Max(1_000_000) Integer plannedHeatPumpCostEur
    ) {}

    /** message: optional edited first message. Without it the draft is sent unchanged. */
    public record ApproveRequest(@Size(max = 4000) String message) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record View(
            UUID id,
            UUID visitId,
            String status,
            String language,
            String channel,
            boolean simulated,
            String agent,
            String autoReplyNote,
            String draftMessage,
            List<TopicView> topics,
            int followUpRounds,
            int maxFollowUpRounds,
            FundingView funding,
            List<MessageView> messages,
            boolean awaitingReply,
            String sourceFilename,
            String demoPath,
            Instant createdAt,
            Instant approvedAt,
            Instant completedAt
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TopicView(String id, String label, String status, String answer, String reason, List<String> photos) {}

    /** status: not_requested, waiting, in_progress, completed, not_eligible, declined, pv_only, incomplete. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FundingView(boolean requested, String status, String line, Integer totalEur) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessageView(UUID id, String direction, String text, boolean redacted, List<String> photos, Instant at) {}
}
