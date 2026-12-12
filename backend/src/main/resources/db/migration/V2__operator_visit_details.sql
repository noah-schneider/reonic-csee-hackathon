ALTER TABLE visits ADD COLUMN details JSONB;
ALTER TABLE item_overrides ADD COLUMN original_item_json TEXT;
