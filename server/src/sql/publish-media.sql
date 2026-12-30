INSERT /* playlist.publish */ INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
    SELECT $1,fingerprint,address,metadata->>'contentRef',metadata->>'title',metadata->>'kind',metadata->>'group',
    metadata->>'providerId',(metadata->>'duration')::integer FROM playlist_stage s
    WHERE upload=$2 AND NOT (metadata ? 'showRef')
    AND NOT EXISTS (SELECT 1 FROM media m WHERE m.owner=$1 AND m.fingerprint=s.fingerprint)
    ORDER BY seq ON CONFLICT(owner,fingerprint) DO NOTHING
