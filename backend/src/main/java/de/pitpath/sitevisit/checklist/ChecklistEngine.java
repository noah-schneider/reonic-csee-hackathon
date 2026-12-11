package de.pitpath.sitevisit.checklist;

import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * Pure-Java port of visualizer/src/lib/checklist.ts:
 * validateChecklist, validateFill, filledParts, tasksOf, hiddenElements, completionStats.
 */
@Component
public class ChecklistEngine {

    public static final Set<String> PARENT_TYPES = Set.of(
            "h360Request", "h360Offer", "h360Installation",
            "b360Request", "b360Offer", "b360Installation",
            "electricalRequest", "electricalOffer", "electricalInstallation"
    );

    public static final Set<String> ATTACHMENT_TYPES = Set.of("Image", "Pdf", "Video", "Both", "All");
    public static final Set<String> SIGNERS = Set.of("User", "Customer", "Other");
    public static final Set<String> FILLABLE_TYPES = Set.of("Radio", "Checkbox", "Image", "Freetext");
    public static final Set<String> INSTALLATION_ONLY = Set.of("PlannedLayout", "Datasheets", "ComponentList", "CircuitPlan");
    public static final Set<String> ALL_ITEM_TYPES = Set.of(
            "Checkbox", "Radio", "Image", "Freetext", "Signature",
            "Title", "Description", "PlannedLayout", "Datasheets", "ComponentList", "CircuitPlan"
    );

    public List<ValidationIssue> validateChecklist(Checklist checklist) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (checklist == null) {
            issues.add(new ValidationIssue("error", "checklist", "Checklist must not be null"));
            return issues;
        }
        if (checklist.type() == null || !PARENT_TYPES.contains(checklist.type())) {
            issues.add(new ValidationIssue("error", "checklist", "Invalid ChecklistParentType: " + checklist.type()));
        }
        if (checklist.blocks() == null) {
            issues.add(new ValidationIssue("error", "checklist", "\"blocks\" must be an array"));
            return issues;
        }

        Map<String, IndexedItem> byId = new LinkedHashMap<>();
        record CondRef(String where, ConditionalAction ca, String scope, int bi, int si, int ii) {}
        List<CondRef> conds = new ArrayList<>();

        for (int bi = 0; bi < checklist.blocks().size(); bi++) {
            ChecklistBlock block = checklist.blocks().get(bi);
            if (block == null) {
                issues.add(new ValidationIssue("error", "block " + (bi + 1), "must be an object"));
                continue;
            }
            String bw = block.name() != null ? block.name() : "block " + (bi + 1);
            requireFields(issues, bw, "name", block.name(), "textColor", block.textColor(), "backgroundColor", block.backgroundColor());
            if (block.conditionalAction() != null) {
                conds.add(new CondRef(bw, block.conditionalAction(), "block", bi, -1, -1));
            }
            if (block.segments() == null) {
                issues.add(new ValidationIssue("error", bw, "\"segments\" must be an array"));
                continue;
            }
            for (int si = 0; si < block.segments().size(); si++) {
                ChecklistSegment seg = block.segments().get(si);
                if (seg == null) {
                    issues.add(new ValidationIssue("error", bw + " > segment " + (si + 1), "must be an object"));
                    continue;
                }
                String sw = bw + " > " + (seg.name() != null ? seg.name() : "segment " + (si + 1));
                requireFields(issues, sw, "name", seg.name(), "textColor", seg.textColor(), "backgroundColor", seg.backgroundColor());
                if (seg.conditionalAction() != null) {
                    conds.add(new CondRef(sw, seg.conditionalAction(), "segment", bi, si, -1));
                }
                if (seg.items() == null) {
                    issues.add(new ValidationIssue("error", sw, "\"items\" must be an array"));
                    continue;
                }
                for (int ii = 0; ii < seg.items().size(); ii++) {
                    ChecklistItem it = seg.items().get(ii);
                    if (it == null) {
                        issues.add(new ValidationIssue("error", sw + " > item " + (ii + 1), "must be an object"));
                        continue;
                    }
                    String iw = sw + " > " + (it.title() != null ? it.title() : "item " + (ii + 1));
                    if (it.id() == null || it.id().isBlank()) {
                        issues.add(new ValidationIssue("error", iw, "\"id\" must be a non-empty string"));
                    } else if (byId.containsKey(it.id())) {
                        issues.add(new ValidationIssue("error", iw, "duplicate item id " + it.id()));
                    } else {
                        byId.put(it.id(), new IndexedItem(bi, si, ii, bw, seg.name(), it));
                    }
                    if (it.type() == null || !ALL_ITEM_TYPES.contains(it.type())) {
                        issues.add(new ValidationIssue("error", iw, "unknown item type \"" + it.type() + "\""));
                        continue;
                    }
                    if (it.conditionalAction() != null) {
                        conds.add(new CondRef(iw, it.conditionalAction(), "item", bi, si, ii));
                    }
                    if (INSTALLATION_ONLY.contains(it.type()) && !"h360Installation".equals(checklist.type())) {
                        issues.add(new ValidationIssue("error", iw, it.type() + " items only occur in h360Installation checklists"));
                    }
                    if ("Signature".equals(it.type()) && (it.signingPersonType() == null || !SIGNERS.contains(it.signingPersonType()))) {
                        issues.add(new ValidationIssue("error", iw, "invalid signingPersonType: " + it.signingPersonType()));
                    }
                    requireItemFields(issues, iw, it);
                    if ("Radio".equals(it.type()) || "Checkbox".equals(it.type()) || "Image".equals(it.type())) {
                        Set<String> partIds = new HashSet<>();
                        for (ChecklistPart part : it.safeParts()) {
                            if (part == null) {
                                issues.add(new ValidationIssue("error", iw, "part must be an object"));
                                continue;
                            }
                            if (part.id() == null || part.id().isBlank()) {
                                issues.add(new ValidationIssue("error", iw, "part missing id"));
                                continue;
                            }
                            if (!partIds.add(part.id())) {
                                issues.add(new ValidationIssue("error", iw, "duplicate part id " + part.id()));
                            }
                            if ("Image".equals(it.type())) {
                                requireFields(issues, iw, "part title", part.title(), "part description", part.description(),
                                        "part required", part.required());
                                int max = part.maxAttachments() == null ? 0 : part.maxAttachments();
                                if (max < 1 || max > 50) {
                                    issues.add(new ValidationIssue("error", iw, "maxAttachments must be 1..50, got " + max));
                                }
                                if (part.allowedAttachmentType() == null || !ATTACHMENT_TYPES.contains(part.allowedAttachmentType())) {
                                    issues.add(new ValidationIssue("error", iw, "invalid allowedAttachmentType: " + part.allowedAttachmentType()));
                                }
                            } else if ("Radio".equals(it.type())) {
                                requireFields(issues, iw, "part text", part.text());
                            } else {
                                requireFields(issues, iw, "part text", part.text(), "part required", part.required());
                            }
                        }
                    }
                }
            }
        }

        for (CondRef ref : conds) {
            ConditionalAction ca = ref.ca();
            if (ca.condition() == null) {
                issues.add(new ValidationIssue("error", ref.where(), "conditionalAction missing condition"));
                continue;
            }
            if (!"show".equals(ca.action()) && !"hide".equals(ca.action())) {
                issues.add(new ValidationIssue("error", ref.where(), "condition action must be show or hide"));
            }
            Condition c = ca.condition();
            requireFields(issues, ref.where(), "condition filled", c.filled(), "condition itemId", c.itemId(), "condition partId", c.partId());
            if (!"partFilled".equals(c.type())) {
                issues.add(new ValidationIssue("error", ref.where(), "condition type must be partFilled"));
            }
            IndexedItem target = byId.get(c.itemId());
            if (target == null) {
                issues.add(new ValidationIssue("error", ref.where(), "condition references unknown item " + c.itemId()));
                continue;
            }
            if (target.item().type() == null || !Set.of("Checkbox", "Radio", "Image").contains(target.item().type())) {
                issues.add(new ValidationIssue("error", ref.where(), "condition target must be Checkbox, Radio or Image"));
            } else if (target.item().safeParts().stream().noneMatch(p -> p != null && Objects.equals(p.id(), c.partId()))) {
                issues.add(new ValidationIssue("error", ref.where(), "condition part " + c.partId() + " not found"));
            }
            boolean earlier = switch (ref.scope()) {
                case "block" -> target.blockIndex() < ref.bi();
                case "segment" -> target.blockIndex() == ref.bi() && target.segmentIndex() < ref.si();
                default -> target.blockIndex() == ref.bi()
                        && target.segmentIndex() == ref.si()
                        && target.itemIndex() < ref.ii();
            };
            if (!earlier) {
                issues.add(new ValidationIssue("error", ref.where(), "condition must reference an earlier element in scope " + ref.scope()));
            }
        }
        return issues;
    }

    private void requireItemFields(List<ValidationIssue> issues, String where, ChecklistItem item) {
        requireFields(issues, where, "title", item.title());
        switch (item.type()) {
            case "Checkbox", "Image" -> requireFields(issues, where, "description", item.description(), "parts", item.parts());
            case "Radio" -> requireFields(issues, where, "description", item.description(), "parts", item.parts(),
                    "required", item.required(), "isDropdown", item.isDropdown());
            case "Freetext" -> requireFields(issues, where, "description", item.description(), "rows", item.rows(),
                    "required", item.required(), "isSingleLine", item.isSingleLine());
            case "Signature" -> requireFields(issues, where, "description", item.description(), "required", item.required(),
                    "locksSegment", item.locksSegment());
            case "Description" -> requireFields(issues, where, "description", item.description());
            case "ComponentList", "PlannedLayout" -> requireFields(issues, where, "itemsToShow", item.itemsToShow());
            case "Datasheets" -> requireFields(issues, where, "datasheetItemsToShow", item.datasheetItemsToShow(),
                    "warrantyItemsToShow", item.warrantyItemsToShow(), "instructionItemsToShow", item.instructionItemsToShow());
            default -> { }
        }
    }

    private void requireFields(List<ValidationIssue> issues, String where, Object... fields) {
        for (int i = 0; i < fields.length; i += 2) {
            if (fields[i + 1] == null) issues.add(new ValidationIssue("error", where, fields[i] + " is required"));
        }
    }

    public List<IndexedItem> indexAllItems(Checklist checklist) {
        List<IndexedItem> result = new ArrayList<>();
        if (checklist == null || checklist.blocks() == null) return result;
        for (int bi = 0; bi < checklist.blocks().size(); bi++) {
            ChecklistBlock block = checklist.blocks().get(bi);
            if (block.segments() == null) continue;
            for (int si = 0; si < block.segments().size(); si++) {
                ChecklistSegment seg = block.segments().get(si);
                if (seg.items() == null) continue;
                for (int ii = 0; ii < seg.items().size(); ii++) {
                    result.add(new IndexedItem(bi, si, ii, block.name(), seg.name(), seg.items().get(ii)));
                }
            }
        }
        return result;
    }

    public Map<String, IndexedItem> indexById(Checklist checklist) {
        Map<String, IndexedItem> map = new LinkedHashMap<>();
        for (IndexedItem idx : indexAllItems(checklist)) {
            map.put(idx.item().id(), idx);
        }
        return map;
    }

    public Optional<ChecklistPart> findPart(ChecklistItem item, Object candidate) {
        if (candidate == null) return Optional.empty();
        String s = String.valueOf(candidate).trim();
        for (ChecklistPart part : item.safeParts()) {
            if (s.equals(part.id())) return Optional.of(part);
        }
        for (ChecklistPart part : item.safeParts()) {
            if (part.text() != null && s.equalsIgnoreCase(part.text().trim())) return Optional.of(part);
            if (part.title() != null && s.equalsIgnoreCase(part.title().trim())) return Optional.of(part);
        }
        return Optional.empty();
    }

    /** Part ids that count as filled: checked Checkbox/Radio parts, Image parts with an upload. */
    @SuppressWarnings("unchecked")
    public Set<String> filledParts(ChecklistItem item, FilledItem filledItem) {
        if (filledItem == null || filledItem.status() == FillStatus.NOT_APPLICABLE) {
            return Set.of();
        }
        Object v = filledItem.value();
        if (v == null) return Set.of();

        Set<String> result = new LinkedHashSet<>();
        if ("Radio".equals(item.type())) {
            if (v instanceof String s) {
                findPart(item, s).ifPresent(p -> result.add(p.id()));
            }
        } else if ("Checkbox".equals(item.type())) {
            if (v instanceof Collection<?> col) {
                for (Object entry : col) {
                    findPart(item, entry).ifPresent(p -> result.add(p.id()));
                }
            }
        } else if ("Image".equals(item.type())) {
            if (v instanceof Map<?, ?> map) {
                for (ChecklistPart p : item.safeParts()) {
                    Object slotVal = map.get(p.id());
                    if (slotVal instanceof Collection<?> files && !files.isEmpty()) {
                        result.add(p.id());
                    }
                }
            }
        }
        return result;
    }

    /** Exact port of tasksOf() from visualizer/src/lib/checklist.ts */
    public List<Task> tasksOf(ChecklistItem item, FilledItem filledItem) {
        boolean na = filledItem != null && filledItem.status() == FillStatus.NOT_APPLICABLE;
        Set<String> filled = filledParts(item, filledItem);
        return switch (item.type()) {
            case "Checkbox" -> item.safeParts().stream()
                    .map(p -> new Task(p.displayLabel(), p.isRequiredFlag(), na || filled.contains(p.id())))
                    .toList();
            case "Image" -> item.safeParts().stream()
                    .map(p -> new Task(p.displayLabel(), p.isRequiredFlag(), na || filled.contains(p.id())))
                    .toList();
            case "Radio" -> List.of(new Task(item.title(), item.isRequiredFlag(), na || !filled.isEmpty()));
            case "Freetext" -> {
                boolean hasText = filledItem != null
                        && filledItem.value() instanceof String s
                        && !s.trim().isEmpty();
                yield List.of(new Task(item.title(), item.isRequiredFlag(), na || hasText));
            }
            default -> List.of();
        };
    }

    /**
     * Exact port of hiddenElements() from visualizer/src/lib/checklist.ts.
     * Returns item IDs that are currently hidden by conditionalAction evaluated in display order.
     */
    public Set<String> hiddenItemIds(Checklist checklist, FilledChecklist fill) {
        Set<String> hiddenItems = new HashSet<>();
        Map<String, ChecklistItem> registered = new LinkedHashMap<>();
        Map<String, FilledItem> fillItems = (fill != null && fill.items() != null) ? fill.items() : Map.of();

        for (ChecklistBlock block : checklist.blocks()) {
            boolean blockHidden = !isVisible(block.conditionalAction(), registered, hiddenItems, fillItems);
            if (block.segments() == null) continue;
            for (ChecklistSegment seg : block.segments()) {
                boolean segHidden = blockHidden || !isVisible(seg.conditionalAction(), registered, hiddenItems, fillItems);
                if (seg.items() == null) continue;
                for (ChecklistItem item : seg.items()) {
                    boolean itemHidden = segHidden || !isVisible(item.conditionalAction(), registered, hiddenItems, fillItems);
                    if (itemHidden) {
                        hiddenItems.add(item.id());
                    }
                    registered.put(item.id(), item);
                }
            }
        }
        return hiddenItems;
    }

    private boolean isVisible(
            ConditionalAction ca,
            Map<String, ChecklistItem> registered,
            Set<String> hiddenItems,
            Map<String, FilledItem> fillItems
    ) {
        if (ca == null || ca.condition() == null) return true;
        Condition c = ca.condition();
        ChecklistItem ref = registered.get(c.itemId());
        boolean refFilled = ref != null
                && !hiddenItems.contains(ref.id())
                && filledParts(ref, fillItems.get(ref.id())).contains(c.partId());
        boolean conditionHolds = (refFilled == Boolean.TRUE.equals(c.filled()));
        return "show".equals(ca.action()) ? conditionHolds : !conditionHolds;
    }

    /** Exact port of validateFill() from visualizer/src/lib/checklist.ts */
    public List<ValidationIssue> validateFill(Checklist checklist, FilledChecklist fill) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (fill == null || fill.items() == null) {
            issues.add(new ValidationIssue("error", "filled checklist", "must contain an items object"));
            return issues;
        }
        Map<String, IndexedItem> byId = indexById(checklist);

        for (Map.Entry<String, FilledItem> entry : fill.items().entrySet()) {
            String id = entry.getKey();
            FilledItem f = entry.getValue();
            IndexedItem known = byId.get(id);
            String where = known != null ? known.breadcrumb() : "filled item " + id;
            if (known == null) {
                issues.add(new ValidationIssue("error", where, "no item with this id in the checklist"));
                continue;
            }
            if (f == null) {
                issues.add(new ValidationIssue("error", where, "filled item must not be null"));
                continue;
            }
            ChecklistItem it = known.item();
            if (f.confidence() != null && (f.confidence() < 0.0 || f.confidence() > 1.0)) {
                issues.add(new ValidationIssue("warning", where, "confidence must be in 0..1, got " + f.confidence()));
            }
            Object v = f.value();
            if (v != null) {
                if ("Signature".equals(it.type())) {
                    issues.add(new ValidationIssue("error", where, "signatures must never be filled by the pipeline"));
                } else if (!FILLABLE_TYPES.contains(it.type())) {
                    issues.add(new ValidationIssue("warning", where, it.type() + " items have nothing to fill"));
                } else if ("Radio".equals(it.type())) {
                    if (!(v instanceof String) || findPart(it, v).isEmpty()) {
                        issues.add(new ValidationIssue("error", where, "value " + v + " is not a valid option id or text"));
                    }
                } else if ("Checkbox".equals(it.type())) {
                    if (!(v instanceof Collection<?> col)) {
                        issues.add(new ValidationIssue("error", where, "value must be an array of option ids or texts"));
                    } else {
                        for (Object x : col) {
                            if (!(x instanceof String) || findPart(it, x).isEmpty()) {
                                issues.add(new ValidationIssue("error", where, "checkbox option " + x + " is not valid"));
                            }
                        }
                    }
                } else if ("Freetext".equals(it.type())) {
                    if (!(v instanceof String)) {
                        issues.add(new ValidationIssue("error", where, "freetext value must be a string"));
                    }
                } else if ("Image".equals(it.type())) {
                    if (!(v instanceof Map<?, ?> map)) {
                        issues.add(new ValidationIssue("error", where, "image value must be a map of { partId: [file names] }"));
                    } else {
                        for (Map.Entry<?, ?> slot : map.entrySet()) {
                            String partId = String.valueOf(slot.getKey());
                            Optional<ChecklistPart> partOpt = it.safeParts().stream()
                                    .filter(p -> partId.equals(p.id()))
                                    .findFirst();
                            if (partOpt.isEmpty()) {
                                issues.add(new ValidationIssue("error", where, partId + " is not an upload slot of this item"));
                            } else if (!(slot.getValue() instanceof Collection<?> files)) {
                                issues.add(new ValidationIssue("error", where, "slot " + partOpt.get().displayLabel() + " must be an array of filenames"));
                            } else if (files.stream().anyMatch(file -> !(file instanceof String))) {
                                issues.add(new ValidationIssue("error", where, "slot " + partOpt.get().displayLabel() + " must contain only filenames"));
                            } else {
                                int max = partOpt.get().maxAttachments() == null ? 50 : partOpt.get().maxAttachments();
                                if (files.size() > max) {
                                    issues.add(new ValidationIssue("error", where,
                                            "slot " + partOpt.get().displayLabel() + " takes at most " + max + " files, got " + files.size()));
                                }
                            }
                        }
                    }
                }
            }
        }
        return issues;
    }

    public CompletionStats computeStats(Checklist checklist, FilledChecklist fill) {
        Set<String> hidden = hiddenItemIds(checklist, fill);
        Map<String, FilledItem> fillItems = (fill != null && fill.items() != null) ? fill.items() : Map.of();

        int totalRequired = 0;
        int doneRequired = 0;
        int filled = 0;
        int missing = 0;
        int conflict = 0;
        int needsHuman = 0;
        int notApplicable = 0;

        for (IndexedItem idx : indexAllItems(checklist)) {
            ChecklistItem item = idx.item();
            if (!item.isFillable()) continue;
            if (hidden.contains(item.id())) continue;

            FilledItem f = fillItems.get(item.id());
            for (Task task : tasksOf(item, f)) {
                if (task.required()) {
                    totalRequired++;
                    if (task.done()) doneRequired++;
                }
            }
            FillStatus status = f != null && f.status() != null ? f.status() : FillStatus.MISSING;
            switch (status) {
                case FILLED -> filled++;
                case MISSING -> missing++;
                case CONFLICT -> conflict++;
                case NEEDS_HUMAN -> needsHuman++;
                case NOT_APPLICABLE -> notApplicable++;
            }
        }
        double pct = totalRequired == 0 ? 100.0 : (doneRequired * 100.0 / totalRequired);
        return new CompletionStats(
                totalRequired, doneRequired, filled, missing, conflict, needsHuman, notApplicable, hidden.size(),
                Math.round(pct * 10.0) / 10.0
        );
    }
}
