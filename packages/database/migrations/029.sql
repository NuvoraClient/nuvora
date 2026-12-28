CREATE TABLE addon_policy(
 singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
 revision integer NOT NULL DEFAULT 1, personal boolean NOT NULL DEFAULT true,
 rules jsonb NOT NULL DEFAULT '[]'
);
INSERT INTO addon_policy DEFAULT VALUES;
ALTER TABLE playbacks ADD COLUMN addon boolean NOT NULL DEFAULT false;
