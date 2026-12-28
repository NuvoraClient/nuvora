CREATE TABLE direct_activity(
 owner integer REFERENCES profiles ON DELETE CASCADE,
 service uuid NOT NULL, ref text NOT NULL, revision integer NOT NULL DEFAULT 0,
 favorite boolean NOT NULL DEFAULT false, seconds double precision NOT NULL DEFAULT 0,
 completed boolean NOT NULL DEFAULT false, visited timestamptz, PRIMARY KEY(owner,service,ref)
 );
 ALTER TABLE profile_connections ADD COLUMN direct_layout jsonb NOT NULL DEFAULT '{}'::jsonb;
