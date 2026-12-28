CREATE TABLE channel_groups(
 id serial PRIMARY KEY,
 owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 name text COLLATE "C" NOT NULL CHECK(length(name) BETWEEN 1 AND 48),
 revision integer NOT NULL DEFAULT 1 CHECK(revision > 0),
 UNIQUE(owner,name)
);
CREATE TABLE channel_group_members(
 group_id integer NOT NULL REFERENCES channel_groups ON DELETE CASCADE,
 media integer NOT NULL REFERENCES media ON DELETE CASCADE,
 PRIMARY KEY(group_id,media)
);
CREATE INDEX channel_memberships ON channel_group_members(media);
