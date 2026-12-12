package de.pitpath.sitevisit.checklist;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import de.pitpath.sitevisit.enums.FillStatus;
import java.util.List;
import java.util.Map;

public final class ChecklistModels {

    private ChecklistModels() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Checklist(
            String name,
            String type,
            List<ChecklistBlock> blocks
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChecklistBlock(
            String name,
            String textColor,
            String backgroundColor,
            ConditionalAction conditionalAction,
            List<ChecklistSegment> segments
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChecklistSegment(
            String name,
            String textColor,
            String backgroundColor,
            ConditionalAction conditionalAction,
            List<ChecklistItem> items
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ConditionalAction(
            String action,
            Condition condition
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Condition(
            String type,
            Boolean filled,
            String itemId,
            String partId
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChecklistItem(
            String id,
            String type,
            String title,
            String description,
            Boolean required,
            Boolean isDropdown,
            Integer rows,
            Boolean isSingleLine,
            Boolean locksSegment,
            String signingPersonType,
            List<ChecklistPart> parts,
            ConditionalAction conditionalAction,
            List<String> itemsToShow,
            List<String> datasheetItemsToShow,
            List<String> warrantyItemsToShow,
            List<String> instructionItemsToShow
    ) {
        public boolean isFillable() {
            return "Radio".equals(type) || "Checkbox".equals(type) || "Image".equals(type) || "Freetext".equals(type);
        }

        public boolean isRequiredFlag() {
            return Boolean.TRUE.equals(required);
        }

        public List<ChecklistPart> safeParts() {
            return parts == null ? List.of() : parts;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChecklistPart(
            String id,
            String text,
            String title,
            String description,
            Boolean required,
            Integer maxAttachments,
            String allowedAttachmentType
    ) {
        public String displayLabel() {
            if (text != null && !text.isBlank()) return text;
            if (title != null && !title.isBlank()) return title;
            return id;
        }

        public boolean isRequiredFlag() {
            return Boolean.TRUE.equals(required);
        }
    }

    /**
     * Exact pipeline output format matching visualizer/src/lib/checklist.ts FilledChecklist.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FilledChecklist(
            Map<String, FilledItem> items,
            List<ChecklistFlag> flags
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FilledItem(
            Object value,
            FillStatus status,
            Double confidence,
            List<Evidence> evidence,
            String note
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Evidence(
            String type,
            String file,
            Integer segment,
            String quote
    ) {
        public static Evidence photo(String file) {
            return new Evidence("photo", file, null, null);
        }

        public static Evidence transcript(int segment, String quote) {
            return new Evidence("transcript", null, segment, quote);
        }

        public static Evidence extra(String file, String quote) {
            return new Evidence("transcript", file, null, quote);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChecklistFlag(
            String level,
            String text
    ) {
        public int severityOrder() {
            if ("high".equalsIgnoreCase(level)) return 0;
            if ("low".equalsIgnoreCase(level)) return 2;
            return 1;
        }
    }

    public record ValidationIssue(
            String level,
            String where,
            String message
    ) {}

    public record Task(
            String label,
            boolean required,
            boolean done
    ) {}

    public record CompletionStats(
            int totalRequiredTasks,
            int doneRequiredTasks,
            int filledItems,
            int missingItems,
            int conflictItems,
            int needsHumanItems,
            int notApplicableItems,
            int hiddenItems,
            double completionPercent
    ) {}

    public record IndexedItem(
            int blockIndex,
            int segmentIndex,
            int itemIndex,
            String blockName,
            String segmentName,
            ChecklistItem item
    ) {
        public String breadcrumb() {
            return blockName + " > " + segmentName + " > " + (item.title() != null ? item.title() : item.id());
        }
    }
}
