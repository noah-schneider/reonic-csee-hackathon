package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;

public record FollowUpRequest(@Email @Size(max = 320) String recipient, @Size(max = 24) String language) {}
