-- Keep comparison results out of the reusable, single-file observation.
ALTER TABLE visit_photos ADD COLUMN series_check_json TEXT;
