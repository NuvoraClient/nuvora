DELETE FROM media m USING affected a WHERE m.id=a.media
    AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.media=m.id)
