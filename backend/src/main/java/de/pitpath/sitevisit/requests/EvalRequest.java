package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record EvalRequest(
        List<@NotNull @Pattern(regexp = EvalRequest.CASE_ID) String> cases,
        @Size(max = 100) String label
) {
    public static final String CASE_ID = "case-(0[1-9]|[1-9][0-9]+)";
}
