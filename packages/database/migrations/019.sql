ALTER TABLE media ADD COLUMN channel_name text CHECK(length(channel_name) BETWEEN 1 AND 80),
    ADD COLUMN channel_number integer CHECK(channel_number BETWEEN 1 AND 999999),
    ADD COLUMN channel_version integer NOT NULL DEFAULT 0 CHECK(channel_version >= 0);
CREATE UNIQUE INDEX assigned_numbers ON media(owner,channel_number) WHERE channel_number IS NOT NULL;
CREATE INDEX edited_channels ON media(owner,id) WHERE channel_name IS NOT NULL OR channel_number IS NOT NULL;
