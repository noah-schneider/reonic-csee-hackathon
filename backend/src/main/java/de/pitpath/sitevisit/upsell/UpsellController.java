package de.pitpath.sitevisit.upsell;

import de.pitpath.sitevisit.constants.AppUrls;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AppUrls.VISITS + "/{visitId}/upsells")
@RequiredArgsConstructor
@Tag(name = "Visit upsells")
public class UpsellController {

    private final UpsellService upsells;

    @GetMapping
    @Operation(summary = "List rule-based additional offers with evidence, decisions and the price summary")
    public UpsellResponse list(@PathVariable UUID visitId) {
        return upsells.get(visitId);
    }

    @PatchMapping
    @Operation(summary = "Record whether an offer was mentioned, whether the customer is interested, or dismiss it")
    public UpsellResponse update(@PathVariable UUID visitId, @Valid @RequestBody UpsellUpdateRequest request) {
        return upsells.update(visitId, request);
    }
}
