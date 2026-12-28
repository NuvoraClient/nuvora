CREATE INDEX programme_titles ON programmes USING gin(to_tsvector('simple',title));
CREATE INDEX guide_groups ON media(owner,category,id) WHERE visible AND kind='live';
CREATE INDEX source_groups ON playlist_items(playlist,category,media) WHERE kind='live';
