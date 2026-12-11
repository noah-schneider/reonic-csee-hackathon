package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record EvalRequest(
        @Size(max = 30) List<@NotNull @Pattern(regexp = "case-(0[1-9]|[12][0-9]|30)") String> cases,
        @Size(max = 100) String label
) {}
