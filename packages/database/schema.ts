export const migrations = [
  `CREATE TABLE accounts(
 id serial primary key,
 username text not null unique,
 password text not null,
 admin boolean not null default false,
 can_import boolean not null default true,
 disabled boolean not null default false
);
CREATE UNIQUE INDEX one_admin ON accounts(admin) WHERE admin;
CREATE TABLE sessions(
 digest text primary key,
 account integer not null references accounts on delete cascade,
 expires timestamptz not null
);
CREATE INDEX session_owner ON sessions(account);
CREATE TABLE audit(
 id serial primary key, actor integer references accounts,
 action text not null, subject integer references accounts, created timestamptz default now()
);
CREATE TABLE media(
 id serial primary key,
 owner integer not null references accounts on delete cascade,
 fingerprint text not null,
 address text not null,
 title text not null,
 kind text not null,
 category text not null,
 provider text not null,
 seconds double precision not null default 0,
 revision integer not null default 0,
 favorite boolean not null default false,
 unique(owner,fingerprint)
);
CREATE INDEX library_page ON media(owner,id);
CREATE INDEX library_kind ON media(owner,kind,id);
CREATE INDEX library_favorites ON media(owner,id) WHERE favorite;
CREATE INDEX library_text ON media USING gin(to_tsvector('simple',title || ' ' || category));`,
  `ALTER TABLE sessions ADD COLUMN id serial UNIQUE;
ALTER TABLE sessions ADD COLUMN started timestamptz NOT NULL DEFAULT now();
ALTER TABLE sessions ADD COLUMN device text NOT NULL DEFAULT 'Browser';
CREATE TABLE pairing (
 digest text PRIMARY KEY,
 issuer integer NOT NULL UNIQUE REFERENCES sessions(id) ON DELETE CASCADE,
 expires timestamptz NOT NULL
);`,
  `ALTER TABLE accounts ADD COLUMN preferred_theme text NOT NULL DEFAULT 'dark' CHECK(preferred_theme IN ('light','dark','oled'));
ALTER TABLE accounts ADD COLUMN locked_theme text CHECK(locked_theme IN ('light','dark','oled'));`,
  `ALTER TABLE sessions ADD COLUMN refresh_digest text UNIQUE;
ALTER TABLE sessions ADD COLUMN access_expires timestamptz;
UPDATE sessions SET access_expires=expires;
ALTER TABLE sessions ALTER COLUMN access_expires SET NOT NULL;
CREATE INDEX session_expiry ON sessions(expires);
CREATE TABLE used_refresh (
 digest text PRIMARY KEY,
 device integer NOT NULL REFERENCES sessions(id) ON DELETE CASCADE
);
CREATE INDEX used_refresh_device ON used_refresh(device);`,
  `ALTER TABLE accounts ALTER COLUMN preferred_theme DROP NOT NULL;
ALTER TABLE accounts ALTER COLUMN preferred_theme DROP DEFAULT;
CREATE TABLE server_settings(
 singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
 default_theme text NOT NULL CHECK(default_theme IN ('light','dark','oled'))
);
INSERT INTO server_settings(default_theme) VALUES('dark');`,
];
