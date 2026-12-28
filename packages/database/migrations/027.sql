ALTER TABLE playlist_items ADD COLUMN connections integer CHECK(connections BETWEEN 1 AND 999999);
    ALTER TABLE playbacks ADD COLUMN provider_key text, ADD COLUMN connections integer;
    CREATE INDEX playback_provider ON playbacks(provider_key);
