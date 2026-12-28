ALTER TABLE media ADD COLUMN channel_position integer CHECK(channel_position>0);
CREATE INDEX channel_order ON media(owner,coalesce(channel_position,id));
