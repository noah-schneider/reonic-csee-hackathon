-- The operator kept a photo despite a quality warning ("Use anyway").
ALTER TABLE visit_photos ADD COLUMN quality_accepted_at TIMESTAMP WITH TIME ZONE;
