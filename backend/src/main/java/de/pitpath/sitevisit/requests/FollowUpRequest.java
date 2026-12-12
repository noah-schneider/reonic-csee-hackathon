package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record FollowUpRequest(
        @Email @Size(max = 320) String recipient,
        @Size(max = 24) String language,
        @Pattern(regexp = "whatsapp|email") String channel,
        @Size(max = 5) List<@NotBlank @Size(max = 255) String> itemIds,
        boolean requestVisitTime
) {}
