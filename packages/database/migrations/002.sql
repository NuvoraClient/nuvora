ALTER TABLE sessions ADD COLUMN id serial UNIQUE;
ALTER TABLE sessions ADD COLUMN started timestamptz NOT NULL DEFAULT now();
ALTER TABLE sessions ADD COLUMN device text NOT NULL DEFAULT 'Browser';
CREATE TABLE pairing (
 digest text PRIMARY KEY,
 issuer integer NOT NULL UNIQUE REFERENCES sessions(id) ON DELETE CASCADE,
 expires timestamptz NOT NULL
);
