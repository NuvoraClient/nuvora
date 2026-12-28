CREATE TABLE profiles(
 id integer PRIMARY KEY DEFAULT nextval('accounts_id_seq'), name text NOT NULL,
 avatar text NOT NULL DEFAULT 'violet', pin text, appearance_group integer REFERENCES appearance_groups ON DELETE SET NULL,
 preferred_theme text, locked_theme text, revision integer NOT NULL DEFAULT 1
);
CREATE UNIQUE INDEX profile_name ON profiles(lower(name));
CREATE TABLE profile_access(
 account integer REFERENCES accounts ON DELETE CASCADE,
 profile integer REFERENCES profiles ON DELETE CASCADE,
 settings boolean NOT NULL, sources boolean NOT NULL,
 PRIMARY KEY(account,profile)
);
CREATE INDEX profile_members ON profile_access(profile);
INSERT INTO profiles(id,name,appearance_group,preferred_theme,locked_theme) SELECT id,username,appearance_group,preferred_theme,locked_theme FROM accounts;
INSERT INTO profile_access SELECT id,id,true,can_import FROM accounts;
ALTER TABLE sessions ADD COLUMN profile integer REFERENCES profiles ON DELETE SET NULL;
UPDATE sessions SET profile=account;
ALTER TABLE server_settings ADD COLUMN enforced jsonb NOT NULL DEFAULT '{}';
ALTER TABLE appearance_groups ADD COLUMN enforced jsonb NOT NULL DEFAULT '{}';
ALTER TABLE media DROP CONSTRAINT media_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE playlists DROP CONSTRAINT playlists_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE playlist_uploads DROP CONSTRAINT playlist_uploads_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE channel_groups DROP CONSTRAINT channel_groups_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE hidden_channels DROP CONSTRAINT hidden_channels_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE sync_state DROP CONSTRAINT sync_state_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE sync_records DROP CONSTRAINT sync_records_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE sync_receipts DROP CONSTRAINT sync_receipts_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
ALTER TABLE sync_policy DROP CONSTRAINT sync_policy_owner_fkey, ADD FOREIGN KEY(owner) REFERENCES profiles ON DELETE CASCADE;
