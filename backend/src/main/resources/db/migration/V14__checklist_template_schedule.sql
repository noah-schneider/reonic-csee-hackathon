-- Existing templates belong to the regular schedule. The seeded original is shared.
ALTER TABLE checklist_templates ADD COLUMN practice_day UUID;
CREATE INDEX checklist_templates_practice_day_idx ON checklist_templates (practice_day, created_at);
