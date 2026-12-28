INSERT INTO playlist_shows SELECT DISTINCT ON(metadata->>'showRef') $1::integer,metadata->>'showRef',metadata->>'title',
        coalesce('i:'||(metadata->>'categoryId'),'n:'||(metadata->>'group')),metadata->>'group',metadata->>'logo',metadata->>'providerId'
        FROM playlist_stage WHERE upload=$2 AND metadata ? 'showRef' ORDER BY metadata->>'showRef',seq
