DELETE FROM guide_settings s WHERE s.playlist=$1 AND NOT EXISTS(
    SELECT 1 FROM playlist_items i WHERE i.playlist=s.playlist AND i.media=s.media AND i.kind='live')
