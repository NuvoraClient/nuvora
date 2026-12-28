CREATE INDEX live_channel_order ON media(owner,coalesce(channel_position,id)) INCLUDE(id,category)
     WHERE visible AND kind='live';
   CREATE INDEX live_channel_moves ON media(owner,channel_position) WHERE visible AND channel_position IS NOT NULL;
   CREATE INDEX live_playlist_page ON playlist_items(playlist,media) INCLUDE(category)
     WHERE usable AND kind='live';
   CREATE INDEX picker_provider ON media(lower(provider));
   ANALYZE media;
   CREATE INDEX picker_show_provider ON playlist_shows(playlist,provider) WHERE provider IS NOT NULL;
