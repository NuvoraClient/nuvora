INSERT INTO lineup SELECT $3,m.id,s.metadata->>'kind',coalesce('i:'||(s.metadata->>'categoryId'),'n:'||(s.metadata->>'group')),s.metadata->>'group'
    FROM playlist_stage s JOIN media m ON m.owner=$1 AND m.fingerprint=s.fingerprint WHERE s.upload=$2 ON CONFLICT DO NOTHING
