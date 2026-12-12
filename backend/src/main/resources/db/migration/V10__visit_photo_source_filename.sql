-- The original label is scoped to the visit. The upload key remains unique across devices.
ALTER TABLE visit_photos ADD COLUMN source_filename VARCHAR(240);
