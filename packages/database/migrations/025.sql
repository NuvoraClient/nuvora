ALTER TABLE playlist_items ADD COLUMN archive_days integer CHECK(archive_days BETWEEN 1 AND 365),
    ADD COLUMN archive_zone text;
