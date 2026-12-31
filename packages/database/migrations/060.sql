-- Only personal changes that could not yet be matched to an authorized item.
CREATE TABLE recovery_pending(
 owner integer REFERENCES profiles ON DELETE CASCADE,
 section text NOT NULL CHECK(section IN ('activity','settings','providers')),
 key text NOT NULL, data jsonb NOT NULL, PRIMARY KEY(owner,section,key)
);
CREATE INDEX recovery_labels ON media(owner,id) WHERE channel_name IS NOT NULL OR channel_number IS NOT NULL OR channel_position IS NOT NULL;
CREATE INDEX recovery_activity ON media(owner,id) WHERE favorite OR seconds>0 OR completed OR progress_updated IS NOT NULL OR live_watched IS NOT NULL;
