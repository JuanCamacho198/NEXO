-- 0042_dictionary_images: nullable image URL and attribution for visual vocabulary associations.
-- Additive and nullable only: no default, no backfill, no index. A pre-existing row
-- stays valid and reads NULL for both columns.
ALTER TABLE dictionary_words ADD COLUMN image_url TEXT;
ALTER TABLE dictionary_words ADD COLUMN image_attribution TEXT;
