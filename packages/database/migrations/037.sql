ALTER TABLE connections ADD COLUMN all_profiles boolean NOT NULL DEFAULT false CHECK (NOT all_profiles OR owner IS NULL);
ALTER TABLE audit ADD COLUMN removed_actor integer, ADD COLUMN removed_subject integer;
DROP TABLE addon_policy;
