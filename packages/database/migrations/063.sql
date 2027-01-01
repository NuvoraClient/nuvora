-- Recovery probes compare the entire reference for equality. The hash
-- index rechecks that value in the heap. Owner scoping stays in the query.
DROP INDEX media_identity;
CREATE INDEX media_identity ON media USING hash(content_ref) WHERE content_ref IS NOT NULL;

-- The versions picker only searches visible movies and episodes.
DROP INDEX picker_provider;
CREATE INDEX picker_provider ON media(lower(provider)) WHERE visible AND kind IN ('vod','episode');

-- Keep pending lists small on incremental imports. The trigram extension
-- is optional, including on installations upgraded from beta 4.
ALTER INDEX library_text SET (gin_pending_list_limit=256);
ALTER INDEX IF EXISTS channel_titles SET (gin_pending_list_limit=256);
