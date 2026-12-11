package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import de.pitpath.sitevisit.ai.JsonSchemaBuilder;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.FollowUpDraft;
import de.pitpath.sitevisit.pipeline.spi.FollowUpGenerator;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class OpenAiFollowUpGenerator implements FollowUpGenerator {

    private final OpenAiClient openAiClient;
    private final OpenAiProperties openAiProperties;
    private final ChecklistEngine checklistEngine;

    public OpenAiFollowUpGenerator(
            OpenAiClient openAiClient,
            OpenAiProperties openAiProperties,
            ChecklistEngine checklistEngine
    ) {
        this.openAiClient = openAiClient;
        this.openAiProperties = openAiProperties;
        this.checklistEngine = checklistEngine;
    }

    @Override
    public FollowUpDraft generate(
            Checklist checklist,
            FilledChecklist filledChecklist,
            String recipient,
            String customerName,
            String language,
            TraceContext traceContext
    ) {
        String effectiveRecipient = (recipient == null || recipient.isBlank()) ? "homeowner" : recipient;
        String effectiveLang = (language == null || language.isBlank()) ? "en" : language;
        Set<String> hidden = checklistEngine.hiddenItemIds(checklist, filledChecklist);
        Map<String, FilledItem> items = filledChecklist != null && filledChecklist.items() != null
                ? filledChecklist.items() : Map.of();

        List<String> gaps = new ArrayList<>();
        for (IndexedItem idx : checklistEngine.indexAllItems(checklist)) {
            ChecklistItem it = idx.item();
            if (!it.isFillable() || hidden.contains(it.id())) continue;
            FilledItem f = items.get(it.id());
            FillStatus status = f != null && f.status() != null ? f.status() : FillStatus.MISSING;
            if (status == FillStatus.MISSING || status == FillStatus.CONFLICT || status == FillStatus.NEEDS_HUMAN) {
                String line = idx.breadcrumb() + " [" + status.wire() + "]";
                if (f != null && f.note() != null && !f.note().isBlank()) {
                    line += " — " + f.note();
                }
                gaps.add(line);
            }
        }

        if (gaps.isEmpty()) {
            return new FollowUpDraft(
                    effectiveRecipient,
                    "Site visit checklist complete",
                    "All required details and photos from the site visit are complete — no follow-up needed.",
                    List.of()
            );
        }

        if (!openAiClient.isConfigured()) {
            String fallbackBody = "Hello" + (customerName != null ? " " + customerName : "") + ",\n\n"
                    + "To finalize your installation plan, could you please provide the following details/photos:\n- "
                    + String.join("\n- ", gaps) + "\n\nThank you!";
            return new FollowUpDraft(effectiveRecipient, "Quick follow-up on your site visit", fallbackBody, gaps);
        }

        String systemPrompt = """
                Draft a concise, friendly, practical follow-up message from a solar/heat-pump installer asking only for the missing photos, clarifications, or conflict checks listed.
                Avoid technical jargon when writing to a homeowner; give simple photo instructions (e.g. open cabinet door, avoid flash glare on meter LCD).
                Write in the requested language.
                """;
        String userPrompt = "Recipient: " + effectiveRecipient
                + "\nCustomer name: " + (customerName != null ? customerName : "Homeowner")
                + "\nLanguage: " + effectiveLang
                + "\nOpen checklist items:\n- " + String.join("\n- ", gaps);

        JsonNode out = openAiClient.chatJson(
                openAiProperties.textModel(),
                systemPrompt,
                userPrompt,
                "follow_up_draft",
                JsonSchemaBuilder.obj()
                        .prop("subject", JsonSchemaBuilder.str())
                        .prop("message", JsonSchemaBuilder.str())
                        .build(),
                "low",
                traceContext,
                "follow-up-draft",
                null
        );

        return new FollowUpDraft(
                effectiveRecipient,
                out.path("subject").asText("Follow-up on your site visit"),
                out.path("message").asText(""),
                gaps
        );
    }
}
