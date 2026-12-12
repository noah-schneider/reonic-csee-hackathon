package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.checklist.Trade;
import java.util.*;

/** Match parallel trade sections by the question and its option labels, never by part IDs.
 * Only the scope is shared. Each occurrence still needs its own value, citations and approval. */
record ProjectChoices(Set<String> ids) {
    private record Question(String section, String title, String description, List<String> options) {}

    static ProjectChoices from(Checklist template) {
        Map<Question, Map<Trade, List<String>>> groups = new HashMap<>();
        for (var block : template.blocks()) {
            if (block.name() == null || block.segments() == null || block.segments().size() != 1) continue;
            var segment = block.segments().getFirst();
            var trade = Trade.from(segment.name());
            if (trade == null || segment.items() == null) continue;
            for (var item : segment.items()) {
                if (!"Radio".equals(item.type()) || item.title() == null || item.safeParts().isEmpty()) continue;
                var options = item.safeParts().stream().map(ChecklistPart::displayLabel).sorted().toList();
                var key = new Question(block.name(), item.title(), item.description(), options);
                groups.computeIfAbsent(key, k -> new EnumMap<>(Trade.class))
                        .computeIfAbsent(trade, t -> new ArrayList<>()).add(item.id());
            }
        }
        Set<String> ids = new HashSet<>();
        for (var group : groups.values()) {
            if (group.size() > 1 && group.values().stream().allMatch(matches -> matches.size() == 1)) {
                group.values().forEach(ids::addAll);
            }
        }
        return new ProjectChoices(Set.copyOf(ids));
    }

    String description(ChecklistItem item) {
        if (!ids.contains(item.id())) return item.description();
        return ("Project decision for all active registrations unless explicitly limited to one trade. "
                + Objects.toString(item.description(), "")).strip();
    }
}
