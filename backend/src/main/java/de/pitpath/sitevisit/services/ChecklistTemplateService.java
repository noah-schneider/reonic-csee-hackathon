package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.ValidationIssue;
import de.pitpath.sitevisit.config.AppProperties;
import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.repositories.ChecklistTemplateRepository;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ChecklistTemplateService {

    private final ChecklistTemplateRepository repository;
    private final ChecklistEngine engine;
    private final AppProperties properties;
    private final ObjectMapper mapper;
    private final VisitJson json;

    public List<ChecklistTemplateEntity> list(UUID day) {
        return repository.findByPracticeDayOrIsDefaultTrueOrderByCreatedAtAscIdAsc(day);
    }

    public ChecklistTemplateEntity get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Checklist template not found"));
    }

    public ChecklistTemplateEntity forSchedule(UUID id, UUID day) {
        ChecklistTemplateEntity entity = get(id);
        if (!entity.isDefault() && !Objects.equals(entity.getPracticeDay(), day)) {
            throw new ResourceNotFoundException("Checklist template not found in this schedule");
        }
        return entity;
    }

    public ChecklistTemplateEntity getDefault() {
        return repository.findFirstByIsDefaultTrueOrderByCreatedAtAsc()
                .orElseThrow(() -> new ResourceNotFoundException("Default checklist template not found"));
    }

    public Checklist read(ChecklistTemplateEntity entity) {
        return json.read(entity.getTemplateJson(), Checklist.class);
    }

    public ChecklistTemplateEntity create(String name, Checklist checklist, UUID day) {
        return create(name, checklist, false, day);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedDefault() throws IOException {
        if (!properties.seedDefaultChecklist() || repository.findFirstByIsDefaultTrueOrderByCreatedAtAsc().isPresent()) return;
        Checklist checklist = mapper.readValue(Path.of(properties.datasetsDir(), "checklist", "checklist.example.en.json").toFile(),
                Checklist.class);
        create(checklist.name() == null || checklist.name().isBlank() ? "Site visit checklist" : checklist.name(), checklist, true, null);
    }

    private ChecklistTemplateEntity create(String name, Checklist checklist, boolean isDefault, UUID day) {
        List<ValidationIssue> errors = engine.validateChecklist(checklist).stream()
                .filter(issue -> "error".equals(issue.level())).toList();
        if (!errors.isEmpty()) throw new BadRequestException("Invalid checklist template. " + errors);
        String displayName = name == null || name.isBlank() ? checklist.name() : name;
        if (displayName == null || displayName.isBlank() || displayName.length() > 255) {
            throw new BadRequestException("Checklist template needs a name of at most 255 characters");
        }
        var entity = new ChecklistTemplateEntity();
        entity.setName(displayName);
        entity.setParentType(checklist.type());
        entity.setDefault(isDefault);
        entity.setPracticeDay(day);
        entity.setTemplateJson(json.write(checklist));
        return repository.save(entity);
    }
}
