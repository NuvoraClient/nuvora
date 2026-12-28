CREATE TABLE appearance_groups(
 id serial PRIMARY KEY,
 name text NOT NULL CHECK(length(name) BETWEEN 1 AND 48),
 theme text NOT NULL CHECK(theme IN ('light','dark','oled'))
);
CREATE UNIQUE INDEX appearance_group_name ON appearance_groups(lower(name));
ALTER TABLE accounts ADD COLUMN appearance_group integer REFERENCES appearance_groups ON DELETE SET NULL;
CREATE INDEX account_group ON accounts(appearance_group);
ALTER TABLE sessions ADD COLUMN preference_key text;
CREATE TABLE device_preferences(
 account integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 preference_key text NOT NULL,
 temporary_session integer REFERENCES sessions(id) ON DELETE CASCADE,
 theme text NOT NULL CHECK(theme IN ('light','dark','oled')),
 PRIMARY KEY(account,preference_key)
);
CREATE INDEX temporary_preferences ON device_preferences(temporary_session);
