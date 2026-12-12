ALTER TABLE visit_photos ADD COLUMN marks_json TEXT;
ALTER TABLE visit_photos ADD COLUMN marks_version BIGINT NOT NULL DEFAULT 0;
