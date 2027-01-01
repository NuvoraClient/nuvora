import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import pg from "pg";
import { migrations } from "../packages/database/schema.ts";
import { measure } from "./benchmark-postgres.ts";
import { digest, token, vault } from "./fixture-crypto.ts";
import { disposable, rustProcess, serverBinary } from "./rust-process.ts";

// Populate the last PostgreSQL schema supported by Server beta 4 before
// starting the Rust binary. No data from a running installation is used.
const size = Number(process.argv[2] ?? 900000);
assert.ok(Number.isInteger(size) && size >= 10000 && size <= 2600000);
assert.equal(migrations.length, 51);
const db = new pg.Client({ connectionString: disposable() });
await db.connect();
const movies = size - Math.floor(size / 10);
const cookie = token();
const key = process.env.NUVORA_MEDIA_KEY;
assert.ok(key);
const cipher = vault(key);
const address = "https://media.invalid/benchmark.mp4";
const sizeBytes = async () =>
  Number((await db.query("SELECT pg_database_size(current_database()) AS bytes")).rows[0].bytes);
const version = async () =>
  (await db.query("SELECT max(version) AS version FROM migrations")).rows[0].version;

try {
  await db.query("CREATE TABLE migrations(version int PRIMARY KEY)");
  for (const [i, sql] of migrations.entries()) {
    await db.query(sql);
    await db.query("INSERT INTO migrations VALUES ($1)", [i + 1]);
  }
  await db.query("INSERT INTO accounts(username,password,admin) VALUES('benchmark','unused',true)");
  await db.query("INSERT INTO profiles(id,name) VALUES (1,'Benchmark')");
  await db.query(
    "INSERT INTO profile_access(account,profile,settings,sources) VALUES(1,1,true,true)",
  );
  await db.query(
    "INSERT INTO sessions(account,profile,digest,expires,access_expires) VALUES(1,1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
    [digest(cookie)],
  );
  await db.query(
    "INSERT INTO connections(label,kind,secret,mode,expose,lan) VALUES ('Fixture','xtream',$1,'api',true,false)",
    [
      cipher.seal(
        JSON.stringify({ url: "https://media.invalid", username: "s", password: token() }),
      ),
    ],
  );
  await db.query("INSERT INTO profile_connections(profile,connection) VALUES (1,1)");
  await db.query("INSERT INTO playlists(owner,name,connection,parts) VALUES(1,'Legacy',1,6)");
  await db.query(
    `WITH saved AS (
    INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,favorite)
     SELECT 1,n::text,$1,CASE WHEN n=$2 THEN 'It (2017)' ELSE 'Movie '||n||' (2025)' END,
      'vod','Group '||(n%100),CASE WHEN n%5=0 OR n=$2 THEN '' ELSE 'tmdb:'||n END,n=$2
     FROM generate_series(1,$2::int) n RETURNING id,title,kind,category,provider)
   INSERT INTO playlist_items(playlist,media,title,kind,category,provider)
   SELECT 1,id,title,kind,category,provider FROM saved`,
    [cipher.seal(address), movies],
  );
  await db.query(
    "INSERT INTO lineup SELECT playlist,media,kind,'n:'||category,category FROM playlist_items",
  );
  await db.query(
    `INSERT INTO playlist_shows(playlist,ref,title,code,category,provider)
    SELECT 1,n::text,'Series '||n||' (2024)','1','Series','tmdb:'||(1000000+n)
    FROM generate_series(1,$1::int) n`,
    [size - movies],
  );
  await db.query("VACUUM ANALYZE");
  const before = await sizeBytes();
  console.log(JSON.stringify({ size, version: await version(), before }));
  let server: Awaited<ReturnType<typeof rustProcess>> | undefined;
  async function start() {
    await measure(
      "Rust startup from schema " + (await version()),
      async () => {
        server = await rustProcess(process.cwd(), {});
      },
      1,
      1,
    );
    assert.ok(server);
    return server;
  }
  const app = await start();
  try {
    const after = await sizeBytes();
    console.log(JSON.stringify({ after, growth: after - before }));
    assert.equal(await version(), 65);
    const headers = {
      cookie: `nuvora=${cookie}`,
      "x-nuvora": "1",
      "content-type": "application/json",
    };
    const lists = await fetch(`${app.base}/api/profile-playlists`, { headers });
    assert.equal(lists.status, 200);
    assert.equal((await lists.json())[0].entries, size);
    const lookup = await fetch(`${app.base}/api/library/matches`, {
      headers,
      method: "POST",
      body: JSON.stringify({ kind: "vod", title: "It", year: 2017 }),
    });
    assert.equal(lookup.status, 200);
    assert.deepEqual(
      (await lookup.json()).items.map((row: { id: number }) => row.id),
      [movies],
    );
    const missing = await db.query("SELECT ref FROM playlist_shows WHERE series IS NULL LIMIT 1");
    assert.equal(missing.rowCount, 0);
  } finally {
    await app.close();
  }
  // Schema 53 can only use independent playlist text for managed rows.
  await db.query("UPDATE playlists SET canonical_search=true WHERE id=1");
  await db.query("UPDATE playlist_items SET uses_media_text=true WHERE playlist=1 AND media=$1", [
    movies,
  ]);
  // A pending encrypted upload must still be usable on either side of
  // the binary-frame migration. Use a body longer than one base64 line.
  const sealed = cipher.seal(address.repeat(100));
  await db.query("INSERT INTO playlist_uploads(token,owner,frames) VALUES('pending',1,1)");
  await db.query("INSERT INTO upload_frames(upload,frame,body) VALUES('pending',0,$1)", [
    Buffer.from(sealed, "base64"),
  ]);
  const pending = async () =>
    (await db.query("SELECT body FROM upload_frames WHERE upload='pending'")).rows[0].body;
  const episodeColumns = async () =>
    (
      await db.query(
        "SELECT indnkeyatts FROM pg_index WHERE indexrelid='episode_sequence'::regclass",
      )
    ).rows[0].indnkeyatts;
  assert.equal(await episodeColumns(), 1);
  execFileSync(serverBinary(), ["rollback-episodes"]);
  assert.equal(await version(), 64);
  assert.equal(await episodeColumns(), 4);
  execFileSync(serverBinary(), ["rollback-lookup"]);
  assert.equal(await version(), 63);
  execFileSync(serverBinary(), ["rollback-indexes"]);
  assert.equal(await version(), 62);
  execFileSync(serverBinary(), ["rollback-schedule"]);
  assert.equal(await version(), 61);
  execFileSync(serverBinary(), ["rollback-progress"]);
  assert.equal(await version(), 60);
  execFileSync(serverBinary(), ["rollback-recovery"]);
  assert.equal(await version(), 59);
  execFileSync(serverBinary(), ["rollback-search"]);
  assert.equal(await version(), 58);
  assert.deepEqual(await pending(), Buffer.from(sealed, "base64"));
  execFileSync(serverBinary(), ["rollback-keys"]);
  assert.equal(await version(), 57);
  assert.equal(await pending(), sealed);
  const upgraded = await start();
  try {
    assert.deepEqual(await pending(), Buffer.from(sealed, "base64"));
  } finally {
    await upgraded.close();
  }
  execFileSync(serverBinary(), ["rollback-keys"]);
  execFileSync(serverBinary(), ["rollback-rebuild"]);
  assert.equal(await version(), 56);
  execFileSync(serverBinary(), ["rollback-upgrade"]);
  assert.equal(await version(), 55);
  execFileSync(serverBinary(), ["rollback-storage"]);
  assert.equal(await version(), 54);
  execFileSync(serverBinary(), ["rollback-imports"]);
  assert.equal(await version(), 53);
  assert.deepEqual(
    (
      await db.query("SELECT uses_media_text FROM playlist_items WHERE playlist=1 AND media=$1", [
        movies,
      ])
    ).rows,
    [{ uses_media_text: false }],
  );
  await (await start()).close();
  assert.equal(await version(), 65);
  await db.query(
    "UPDATE playlists SET catalog_digest=ARRAY['live','movies','series'],refresh_revision=1 WHERE id=1",
  );
  await db.query("INSERT INTO unversioned_expansions VALUES(1,'1')");
  execFileSync(serverBinary(), ["rollback-refresh"]);
  assert.equal(await version(), 52);
  assert.equal(
    (await db.query("SELECT catalog_digest FROM playlists WHERE id=1")).rows[0].catalog_digest,
    null,
  );
  await (await start()).close();
  assert.equal(await version(), 65);
  execFileSync(serverBinary(), ["rollback-refresh"]);
  assert.equal(await version(), 52);
  await measure(
    "offline catalog rollback",
    async () => {
      execFileSync(serverBinary(), ["rollback-catalog"]);
    },
    1,
    1,
  );
  assert.equal(await version(), 51);
  const saved = await db.query("SELECT address FROM media WHERE favorite AND id=$1", [movies]);
  assert.equal(cipher.open(saved.rows[0].address), address);
  assert.equal((await db.query("SELECT count(*)::int AS n FROM playlist_items")).rows[0].n, movies);
  assert.equal(
    (await db.query("SELECT count(*)::int AS n FROM playlist_shows")).rows[0].n,
    size - movies,
  );
  console.log("Populated upgrade, indexed lookup, totals, backfill and rollback passed");
} finally {
  await db.end();
}
