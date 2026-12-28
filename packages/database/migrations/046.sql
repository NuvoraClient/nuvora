ALTER TABLE connections ADD COLUMN addon_disabled jsonb NOT NULL DEFAULT '[]';
   ALTER TABLE profile_connections ADD COLUMN addon_hidden jsonb NOT NULL DEFAULT '[]';
