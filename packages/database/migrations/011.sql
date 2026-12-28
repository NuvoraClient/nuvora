ALTER TABLE media ADD COLUMN progress_updated timestamptz;
CREATE INDEX library_continue ON media(owner, progress_updated DESC NULLS LAST, id DESC)
 WHERE seconds > 0 AND kind IN ('vod','episode');
