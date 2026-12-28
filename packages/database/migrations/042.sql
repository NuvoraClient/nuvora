ALTER TABLE accounts DROP COLUMN can_record;
ALTER TABLE profile_access DROP COLUMN can_record;
DROP VIEW active_items;
ALTER TABLE playlist_items DROP COLUMN recordable;
CREATE VIEW active_items AS SELECT * FROM playlist_items WHERE usable;
