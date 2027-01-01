import { readFileSync } from "node:fs";

// PGlite transfer sources and the rollback reference stop at beta 4.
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
  `CREATE TABLE appearance_groups(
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
CREATE INDEX temporary_preferences ON device_preferences(temporary_session);`,
  `ALTER TABLE accounts ADD COLUMN device_limit integer
    CHECK(device_limit IS NULL OR (device_limit > 0 AND NOT admin));`,
  `CREATE TABLE appearance_templates(
 id serial PRIMARY KEY,
 name text NOT NULL CHECK(length(name) BETWEEN 1 AND 48),
 mode text NOT NULL CHECK(mode IN ('preference','lock')),
 theme text CHECK(theme IN ('light','dark','oled')),
 revision integer NOT NULL DEFAULT 1 CHECK(revision > 0)
);
CREATE UNIQUE INDEX appearance_template_name ON appearance_templates(lower(name));`,
  `ALTER TABLE accounts ADD COLUMN playback_limit integer
    CHECK(playback_limit IS NULL OR (playback_limit > 0 AND NOT admin));
CREATE TABLE playbacks(
 id serial PRIMARY KEY,
 device integer NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
 expires timestamptz NOT NULL
);
CREATE INDEX playback_device ON playbacks(device);
CREATE INDEX playback_expiry ON playbacks(expires);`,
  `ALTER TABLE sessions ADD COLUMN name text CHECK(length(name) BETWEEN 1 AND 48);`,
  `ALTER TABLE media ADD COLUMN progress_updated timestamptz;
CREATE INDEX library_continue ON media(owner, progress_updated DESC NULLS LAST, id DESC)
 WHERE seconds > 0 AND kind IN ('vod','episode');`,
  `ALTER TABLE media ADD COLUMN duration integer CHECK(duration BETWEEN 1 AND 31536000);`,
  `ALTER TABLE media ADD COLUMN visible boolean NOT NULL DEFAULT true;
CREATE TABLE playlists(
 id serial PRIMARY KEY, owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 name text NOT NULL, enabled boolean NOT NULL DEFAULT true, quick boolean NOT NULL DEFAULT false,
 revision integer NOT NULL DEFAULT 1, handle uuid NOT NULL DEFAULT gen_random_uuid()
);
CREATE INDEX playlist_owner ON playlists(owner,id);
CREATE UNIQUE INDEX quick_imports ON playlists(owner) WHERE quick;
CREATE TABLE playlist_items(
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 media integer NOT NULL REFERENCES media ON DELETE CASCADE,
 title text NOT NULL,kind text NOT NULL,category text NOT NULL,provider text NOT NULL,duration integer,
 PRIMARY KEY(playlist,media)
);
CREATE INDEX media_sources ON playlist_items(media,playlist);
INSERT INTO playlists(owner,name,quick) SELECT DISTINCT owner,'Imported files',true FROM media;
INSERT INTO playlist_items SELECT p.id,m.id,m.title,m.kind,m.category,m.provider,m.duration
 FROM media m JOIN playlists p ON p.owner=m.owner;
CREATE UNLOGGED TABLE playlist_uploads(
 token text PRIMARY KEY, owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 expires timestamptz NOT NULL DEFAULT now()+interval '30 minutes'
);
CREATE INDEX stage_expiry ON playlist_uploads(expires);
CREATE UNLOGGED TABLE playlist_stage(
 upload text NOT NULL REFERENCES playlist_uploads ON DELETE CASCADE,
 fingerprint text NOT NULL, address text NOT NULL, seq bigserial, metadata jsonb NOT NULL,
 PRIMARY KEY(upload,fingerprint)
);`,
  `CREATE TABLE programmes(
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 channel text NOT NULL, starts bigint NOT NULL, ends bigint NOT NULL,
 title text NOT NULL, description text NOT NULL,
 PRIMARY KEY(playlist,channel,starts)
);
CREATE INDEX live_providers ON playlist_items(playlist,provider) WHERE kind='live';
CREATE UNLOGGED TABLE guide_stage(
 upload text NOT NULL, expires timestamptz NOT NULL DEFAULT now()+interval '30 minutes',
 channel text NOT NULL, starts bigint NOT NULL, ends bigint NOT NULL,
 title text NOT NULL, description text NOT NULL,
 PRIMARY KEY(upload,channel,starts)
);
CREATE INDEX guide_expiry ON guide_stage(expires);`,
  `CREATE INDEX programme_titles ON programmes USING gin(to_tsvector('simple',title));
CREATE INDEX guide_groups ON media(owner,category,id) WHERE visible AND kind='live';
CREATE INDEX source_groups ON playlist_items(playlist,category,media) WHERE kind='live';`,
  `CREATE TABLE guide_settings(
 playlist integer NOT NULL REFERENCES playlists ON DELETE CASCADE,
 media integer NOT NULL REFERENCES media ON DELETE CASCADE,
 channel text, minutes integer NOT NULL CHECK(minutes BETWEEN -1440 AND 1440),
 PRIMARY KEY(playlist,media)
);
CREATE INDEX manual_channels ON guide_settings(playlist,channel) WHERE channel IS NOT NULL;`,
  `ALTER TABLE playlists ADD COLUMN display_position integer CHECK(display_position > 0);`,
  `CREATE TABLE channel_groups(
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
CREATE INDEX channel_memberships ON channel_group_members(media);`,
  `ALTER TABLE media ADD COLUMN channel_name text CHECK(length(channel_name) BETWEEN 1 AND 80),
    ADD COLUMN channel_number integer CHECK(channel_number BETWEEN 1 AND 999999),
    ADD COLUMN channel_version integer NOT NULL DEFAULT 0 CHECK(channel_version >= 0);
CREATE UNIQUE INDEX assigned_numbers ON media(owner,channel_number) WHERE channel_number IS NOT NULL;
CREATE INDEX edited_channels ON media(owner,id) WHERE channel_name IS NOT NULL OR channel_number IS NOT NULL;`,
  `CREATE TABLE hidden_channels(
 id serial PRIMARY KEY,
 owner integer NOT NULL REFERENCES accounts ON DELETE CASCADE,
 media integer UNIQUE REFERENCES media ON DELETE CASCADE,
 name text NOT NULL
);
CREATE UNIQUE INDEX hidden_provider_group ON hidden_channels(owner,name) WHERE media IS NULL;
CREATE INDEX hidden_page ON hidden_channels(owner,id);`,
  `ALTER TABLE media ADD COLUMN channel_position integer CHECK(channel_position>0);
CREATE INDEX channel_order ON media(owner,coalesce(channel_position,id));`,
  `ALTER TABLE playlist_items ADD COLUMN logo text;
CREATE TABLE channel_logos(
 media integer PRIMARY KEY REFERENCES media ON DELETE CASCADE,
 revision integer NOT NULL CHECK(revision>0),
 pixels text CHECK(length(pixels)=32768)
);`,
  `ALTER TABLE playbacks ADD COLUMN media integer REFERENCES media ON DELETE SET NULL,
    ADD COLUMN reported boolean NOT NULL DEFAULT false;
CREATE INDEX playback_media ON playbacks(media);
ALTER TABLE media ADD COLUMN live_watched integer CHECK(live_watched>0);
CREATE UNIQUE INDEX live_history ON media(owner,live_watched) WHERE live_watched IS NOT NULL;`,
  `ALTER TABLE programmes ADD COLUMN artwork text;
ALTER TABLE guide_stage ADD COLUMN artwork text;`,
  `ALTER TABLE playlist_items ADD COLUMN archive_days integer CHECK(archive_days BETWEEN 1 AND 365),
    ADD COLUMN archive_zone text;`,
  `ALTER TABLE media ADD COLUMN completed boolean NOT NULL DEFAULT false;
    ALTER TABLE playlist_items ADD COLUMN series text, ADD COLUMN season integer, ADD COLUMN episode integer;
    CREATE INDEX episode_sequence ON playlist_items(series,season,episode,media) WHERE series IS NOT NULL;`,
  `ALTER TABLE playlist_items ADD COLUMN connections integer CHECK(connections BETWEEN 1 AND 999999);
    ALTER TABLE playbacks ADD COLUMN provider_key text, ADD COLUMN connections integer;
    CREATE INDEX playback_provider ON playbacks(provider_key);`,
  `ALTER TABLE accounts ADD COLUMN can_record boolean NOT NULL DEFAULT false;
    ALTER TABLE playlist_items ADD COLUMN recordable boolean NOT NULL DEFAULT false;
    ALTER TABLE playbacks ADD COLUMN capture boolean NOT NULL DEFAULT false;`,
  `CREATE TABLE addon_policy(
 singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
 revision integer NOT NULL DEFAULT 1, personal boolean NOT NULL DEFAULT true,
 rules jsonb NOT NULL DEFAULT '[]'
);
INSERT INTO addon_policy DEFAULT VALUES;
ALTER TABLE playbacks ADD COLUMN addon boolean NOT NULL DEFAULT false;`,
  `ALTER TABLE playlists ADD COLUMN parts integer NOT NULL DEFAULT 15;
ALTER TABLE playlist_items ADD COLUMN usable boolean NOT NULL DEFAULT true;
CREATE VIEW active_items AS SELECT * FROM playlist_items WHERE usable;
CREATE TABLE lineup(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 media integer REFERENCES media ON DELETE CASCADE,
 kind text NOT NULL, code text NOT NULL, category text NOT NULL,
 PRIMARY KEY(playlist,media,kind,code)
);
CREATE INDEX lineup_by_group ON lineup(playlist,kind,code);
INSERT INTO lineup SELECT playlist,media,kind,'n:'||category,category FROM playlist_items;
CREATE TABLE lineup_selection(
 playlist integer REFERENCES playlists ON DELETE CASCADE, kind text, code text,
 PRIMARY KEY(playlist,kind,code)
);
CREATE TABLE playlist_shows(
 playlist integer REFERENCES playlists ON DELETE CASCADE, ref text, title text NOT NULL,
 code text NOT NULL, category text NOT NULL, poster text,
 PRIMARY KEY(playlist,ref)
);
ALTER TABLE playlist_stage DROP CONSTRAINT playlist_stage_pkey;
ALTER TABLE playlist_stage ADD COLUMN bucket text NOT NULL DEFAULT '';
ALTER TABLE playlist_stage ADD PRIMARY KEY(upload,fingerprint,bucket);`,
  `CREATE TABLE group_order(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 kind text NOT NULL, category text NOT NULL, position bigint NOT NULL,
 PRIMARY KEY(playlist,kind,category)
);`,
  `CREATE TABLE sync_state(
 owner integer PRIMARY KEY REFERENCES accounts ON DELETE CASCADE,
 epoch uuid NOT NULL DEFAULT gen_random_uuid(), cursor integer NOT NULL DEFAULT 0
);
CREATE TABLE sync_records(
 owner integer REFERENCES accounts ON DELETE CASCADE,
 name text NOT NULL, revision integer NOT NULL, data jsonb,
 PRIMARY KEY(owner,name), UNIQUE(owner,revision)
);
CREATE TABLE sync_receipts(
 owner integer REFERENCES accounts ON DELETE CASCADE, operation uuid,
 result jsonb NOT NULL, created timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(owner,operation)
);
CREATE TABLE sync_policy(
 owner integer REFERENCES accounts ON DELETE CASCADE,
 name text NOT NULL,data jsonb NOT NULL,PRIMARY KEY(owner,name)
);
CREATE TABLE refresh_leases(
 playlist integer REFERENCES playlists ON DELETE CASCADE, kind text,
 holder integer, expires timestamptz, updated timestamptz,
 PRIMARY KEY(playlist,kind)
);
ALTER TABLE sessions ADD COLUMN synced timestamptz;`,
  `ALTER TABLE server_settings ADD COLUMN preferences jsonb NOT NULL DEFAULT '{}';
ALTER TABLE appearance_groups ADD COLUMN preferences jsonb NOT NULL DEFAULT '{}';
CREATE TABLE settings_templates(id serial PRIMARY KEY,name text NOT NULL,revision integer NOT NULL DEFAULT 1,settings jsonb NOT NULL);
CREATE UNIQUE INDEX settings_template_name ON settings_templates(lower(name));`,
  `CREATE TABLE profiles(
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
`,
  `CREATE TABLE connections (
 identity uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
 id serial PRIMARY KEY, label text NOT NULL, kind text NOT NULL, secret text NOT NULL,
 mode text NOT NULL, expose boolean NOT NULL, lan boolean NOT NULL, capacity integer,
 owner integer REFERENCES profiles ON DELETE CASCADE, revision integer NOT NULL DEFAULT 1,
 hours integer NOT NULL DEFAULT 24,guide_hours integer NOT NULL DEFAULT 24,
 refreshed timestamptz,guided timestamptz,last_error text,lease timestamptz
);
CREATE TABLE profile_connections (
 profile integer REFERENCES profiles ON DELETE CASCADE,
 connection integer REFERENCES connections ON DELETE CASCADE,
 enabled boolean NOT NULL DEFAULT true, PRIMARY KEY(profile,connection)
);
ALTER TABLE playlists ADD COLUMN connection integer REFERENCES connections ON DELETE RESTRICT;
CREATE UNIQUE INDEX service_playlist ON playlists(owner,connection) WHERE connection IS NOT NULL;
ALTER TABLE playbacks ADD COLUMN connection integer REFERENCES connections ON DELETE CASCADE;`,
  `ALTER TABLE profile_access ADD COLUMN can_record boolean NOT NULL DEFAULT false;
UPDATE profile_access x SET can_record=a.admin OR a.can_record FROM accounts a WHERE a.id=x.account;
ALTER TABLE audit ADD COLUMN resource integer;`,
  `ALTER TABLE connections ADD COLUMN all_profiles boolean NOT NULL DEFAULT false CHECK (NOT all_profiles OR owner IS NULL);
ALTER TABLE audit ADD COLUMN removed_actor integer, ADD COLUMN removed_subject integer;
DROP TABLE addon_policy;`,
  `ALTER TABLE profiles ADD COLUMN identity uuid UNIQUE NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE profiles ADD COLUMN created_for integer UNIQUE REFERENCES accounts ON DELETE SET NULL;
UPDATE profiles p SET created_for=x.account FROM profile_access x WHERE x.profile=p.id AND x.account=p.id;`,
  `ALTER TABLE media ADD COLUMN content_ref text;
CREATE INDEX media_identity ON media(owner,content_ref) WHERE content_ref IS NOT NULL;
CREATE TABLE retained_activity(
 owner integer REFERENCES profiles ON DELETE CASCADE,
 content_ref text NOT NULL, title text NOT NULL, kind text NOT NULL,
 favorite boolean NOT NULL, seconds double precision NOT NULL, completed boolean NOT NULL,
 progress_updated timestamptz, live_watched integer, PRIMARY KEY(owner,content_ref)
);`,
  `ALTER TABLE connections ADD COLUMN parts integer NOT NULL DEFAULT 15 CHECK(parts BETWEEN 1 AND 15),
 ADD COLUMN provider_progress boolean NOT NULL DEFAULT false CHECK(NOT provider_progress OR (owner IS NOT NULL AND kind IN ('jellyfin','emby','plex')));
CREATE TABLE preferred_groups(
 playlist integer REFERENCES playlists ON DELETE CASCADE,
 kind text NOT NULL, category text NOT NULL, position integer NOT NULL,
 PRIMARY KEY(playlist,kind,category)
);`,
  `CREATE TABLE direct_activity(
 owner integer REFERENCES profiles ON DELETE CASCADE,
 service uuid NOT NULL, ref text NOT NULL, revision integer NOT NULL DEFAULT 0,
 favorite boolean NOT NULL DEFAULT false, seconds double precision NOT NULL DEFAULT 0,
 completed boolean NOT NULL DEFAULT false, visited timestamptz, PRIMARY KEY(owner,service,ref)
 );
 ALTER TABLE profile_connections ADD COLUMN direct_layout jsonb NOT NULL DEFAULT '{}'::jsonb;`,
  `ALTER TABLE accounts DROP COLUMN can_record;
ALTER TABLE profile_access DROP COLUMN can_record;
DROP VIEW active_items;
ALTER TABLE playlist_items DROP COLUMN recordable;
CREATE VIEW active_items AS SELECT * FROM playlist_items WHERE usable;`,
  `CREATE FUNCTION guide_art_title(text) RETURNS text LANGUAGE sql IMMUTABLE STRICT AS
   $$ SELECT lower(btrim(regexp_replace(btrim($1), ' +[(][12][0-9]{3}[)]$', ''))) $$;
   CREATE INDEX guide_movie_art ON playlist_items (guide_art_title(title),playlist)
     WHERE kind='vod' AND usable AND logo IS NOT NULL;
   CREATE INDEX guide_series_art ON playlist_shows (guide_art_title(title),playlist)
     WHERE poster IS NOT NULL;`,
  `ALTER TABLE playlist_shows ADD COLUMN provider text;`,
  `ALTER TABLE playbacks ADD COLUMN paused boolean NOT NULL DEFAULT false;`,
  `ALTER TABLE connections ADD COLUMN addon_disabled jsonb NOT NULL DEFAULT '[]';
   ALTER TABLE profile_connections ADD COLUMN addon_hidden jsonb NOT NULL DEFAULT '[]';`,
  `CREATE TABLE sync_writers(
    owner integer REFERENCES profiles ON DELETE CASCADE,
    epoch uuid NOT NULL, writer uuid NOT NULL, sequence integer NOT NULL CHECK (sequence>0),
    fingerprint text NOT NULL, results jsonb NOT NULL,
    PRIMARY KEY(owner,epoch,writer)
  );`,
  `CREATE INDEX live_channel_order ON media(owner,coalesce(channel_position,id)) INCLUDE(id,category)
     WHERE visible AND kind='live';
   CREATE INDEX live_channel_moves ON media(owner,channel_position) WHERE visible AND channel_position IS NOT NULL;
   CREATE INDEX live_playlist_page ON playlist_items(playlist,media) INCLUDE(category)
     WHERE usable AND kind='live';
   CREATE INDEX picker_provider ON media(lower(provider));
   ANALYZE media;
   CREATE INDEX picker_show_provider ON playlist_shows(playlist,provider) WHERE provider IS NOT NULL;`,
  // External PostgreSQL can accelerate literal substring matching. Keep the
  // same queries usable on embedded or restricted installations without contrib.
  `DO $picker$
   BEGIN
     IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name='pg_trgm') THEN
       CREATE EXTENSION IF NOT EXISTS pg_trgm;
       CREATE INDEX picker_titles ON media USING gin(lower(title) gin_trgm_ops)
         WHERE visible AND kind IN ('vod','episode');
       CREATE INDEX picker_show_titles ON playlist_shows USING gin(lower(title) gin_trgm_ops);
     END IF;
   EXCEPTION WHEN insufficient_privilege OR undefined_object THEN
     RAISE NOTICE 'Title indexing unavailable';
   END $picker$;`,
  `ALTER TABLE connections ADD COLUMN refresh_schedule jsonb, ADD COLUMN guide_schedule jsonb,
    ADD COLUMN refresh_due timestamptz, ADD COLUMN guide_due timestamptz;`,
  `ALTER TABLE sessions ADD COLUMN client jsonb, ADD COLUMN reported timestamptz, ADD COLUMN reminder uuid;`,
];

export const postgresMigrations = [
  ...migrations,
  readFileSync(new URL("./migrations/052.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/053.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/054.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/055.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/056.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/057.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/058.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/059.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/060.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/061.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/062.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/063.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/064.sql", import.meta.url), "utf8"),
  readFileSync(new URL("./migrations/065.sql", import.meta.url), "utf8"),
];
