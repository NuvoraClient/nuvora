INSERT INTO media(owner,fingerprint,address,content_ref,title,kind,category,provider,duration)
    SELECT $1,fingerprint,address,metadata->>'contentRef',metadata->>'title',metadata->>'kind',metadata->>'group',
    metadata->>'providerId',(metadata->>'duration')::integer FROM playlist_stage
    WHERE upload=$2 AND NOT (metadata ? 'showRef') ORDER BY seq ON CONFLICT(owner,fingerprint) DO NOTHING
