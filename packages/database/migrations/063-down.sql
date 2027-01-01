ALTER INDEX IF EXISTS channel_titles RESET (gin_pending_list_limit);
ALTER INDEX library_text RESET (gin_pending_list_limit);
DROP INDEX picker_provider;
CREATE INDEX picker_provider ON media(lower(provider));
DROP INDEX media_identity;
CREATE INDEX media_identity ON media(owner,content_ref) WHERE content_ref IS NOT NULL;
DELETE FROM migrations WHERE version=63;
