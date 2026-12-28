CREATE TABLE hidden_channels(
 id serial PRIMARY KEY,
 owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 media integer UNIQUE REFERENCES media ON DELETE CASCADE,
 name text NOT NULL
);
CREATE UNIQUE INDEX hidden_provider_group ON hidden_channels(owner,name) WHERE media IS NULL;
CREATE INDEX hidden_page ON hidden_channels(owner,id);
