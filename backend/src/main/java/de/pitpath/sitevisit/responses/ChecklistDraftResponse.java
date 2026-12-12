package de.pitpath.sitevisit.responses;

import java.util.List;

public record ChecklistDraftResponse(String name, List<Task> tasks) {
    public record Task(String title, String description, String type, boolean required,
                       List<String> options, int maxAttachments) {}
}
