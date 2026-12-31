import assert from "node:assert/strict";
import test from "node:test";
import pg from "pg";
import { migrations, postgresMigrations } from "../packages/database/schema.ts";
import { token } from "./fixture-crypto.ts";
import { privateDatabase, rustInstallation } from "./rust-installation.ts";

test("catalog matching targets authorized releases, exact episode coordinates and series", async (t) => {
  const { db, api, base } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  assert.equal((await api(cookie, "me")).catalogVersion, 4);
  const match = (payload: object, status = 200) => api(cookie, "library/matches", payload, status);
  const movie = { kind: "vod", title: "It", year: 2017, providers: ["tt1396484", "tmdb:346364"] };
  await api("", "library/matches", movie, 401);
  for (const [key, status] of [
    ["x-nuvora-account", 401],
    ["x-nuvora-profile", 403],
  ] as const) {
    const stale = await fetch(base + "/api/library/matches", {
      method: "POST",
      headers: { cookie, "content-type": "application/json", "x-nuvora": "1", [key]: "2" },
      body: JSON.stringify(movie),
    });
    assert.equal(stale.status, status);
  }
  for (const bad of [
    { kind: "live" },
    { after: -1 },
    { playlist: 0 },
    { season: 1 },
    { kind: "episode", season: 1 },
    { kind: "series" },
    { title: "" },
    { providers: ["%"] },
    { afterRef: "x" },
    { corrected: [-1] },
    { owner: 1 },
  ]) {
    await match({ ...movie, ...bad }, 400);
  }
  await db.query("INSERT INTO profiles(id,name) VALUES(2,'Second')");
  await db.query(
    "INSERT INTO playlists(owner,name,enabled) VALUES(1,'Alpha',true),(1,'Beta',true),(2,'Second',true),(1,'Off',false)",
  );
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,visible)
    SELECT CASE WHEN n=8 THEN 2 ELSE 1 END,n::text,'private',title,kind,'Group',provider,n<>10 FROM (VALUES
    (1,'It (2017) 4K','vod',''),(2,'Another name','vod','imdb:tt1396484'),
    (3,'It (1990)','vod',''),(4,'It (2017)','vod','tmdb:123'),
    (5,'Dub [tmdb:346364]','vod',''),(6,'Night (2024) S01E01 Pilot','episode',''),
    (7,'Night (2024) S01E02 Part Two','episode',''),(8,'It (2017)','vod',''),
    (9,'It (2017)','vod',''),(10,'It (2017)','vod',''),(11,'It (2017)','vod',''),
    (12,'Dub','episode','tmdb:555:01:01'),(13,'Night S01E01','episode',''),
    (14,'Night (2024)','episode',''),(15,'Ｔôkyô 東京 (2025)','vod','')) AS x(n,title,kind,provider)`);
  await db.query(`INSERT INTO playlist_items(playlist,media,title,kind,category,provider,usable,season,episode)
    SELECT CASE id WHEN 8 THEN 3 WHEN 9 THEN 4 ELSE 1 END,id,title,kind,category,provider,id<>11,
      CASE WHEN id=14 THEN 1 END,CASE WHEN id=14 THEN 1 END FROM media`);
  await db.query(
    "INSERT INTO playlist_items(playlist,media,title,kind,category,provider) SELECT 2,id,title,kind,'Second group',provider FROM media WHERE id=1",
  );
  const ids = async (payload: object) =>
    (await match(payload)).items.map((v: { id: number }) => v.id);
  assert.deepEqual(await ids(movie), [1, 2, 5]);
  assert.deepEqual(await ids({ ...movie, after: 2 }), [5]);
  assert.deepEqual(await ids({ ...movie, year: undefined }), [2, 5]);
  assert.deepEqual(await ids({ ...movie, corrected: [3, 8, 9, 10, 11] }), [1, 2, 3, 5]);
  assert.deepEqual(await ids({ ...movie, playlist: 3 }), []);
  assert.deepEqual(await ids({ ...movie, exclude: [1] }), [1]);
  const scoped = (await match({ ...movie, playlist: 2 })).items;
  assert.equal(scoped[0].category, "Second group");
  assert.equal(scoped[0].address, undefined);
  assert.equal(scoped[0].connection, undefined);
  assert.deepEqual(await ids({ kind: "vod", title: "Tôkyô · 東京", year: 2025 }), [15]);
  const episode = {
    kind: "episode",
    title: "Night",
    year: 2024,
    season: 1,
    episode: 1,
    providers: ["tmdb:555:1:1"],
  };
  assert.deepEqual(await ids(episode), [6, 12, 14]);
  assert.deepEqual(await ids({ ...episode, playlist: 1 }), [6, 12, 13, 14]);
  await db.query(`INSERT INTO playlist_shows(playlist,ref,title,code,category,provider)
    VALUES (1,'01','Night (2024)','a','A',null),(1,'02','Night','a','A',null),
    (1,'03','Dub','a','A','tmdb:555'),(1,'04','Night (2023)','b','B',null),
    (1,'05','Night Watch','a','A',null),(3,'06','Night','a','A',null)`);
  await db.query("INSERT INTO lineup_selection VALUES (1,'episode',''),(1,'episode','a')");
  const shows = { kind: "series", title: "Night", playlist: 1, providers: ["tmdb:555"] };
  const refs = async (payload: object) =>
    (await match(payload)).items.map((s: { ref: string }) => s.ref);
  assert.deepEqual(await refs(shows), ["01", "02", "03"]);
  assert.deepEqual(await refs({ ...shows, afterRef: "01" }), ["02", "03"]);
  assert.deepEqual(await refs({ ...shows, playlist: 3 }), []);
  const listings = await api(cookie, "playlists");
  assert.equal(listings.find((p: { id: number }) => p.id === 1).entries, 18);
  // Even stale playlist flags cannot authorize a lost service assignment.
  await db.query(
    "INSERT INTO connections(label,kind,secret,mode,expose,lan) VALUES('Test','xtream','unused','api',true,false)",
  );
  await db.query("UPDATE playlists SET connection=1 WHERE id=1");
  const corrected = { ...movie, playlist: 1, corrected: [3] };
  assert.deepEqual(await ids(corrected), []);
  assert.deepEqual(await refs(shows), []);
  await db.query("INSERT INTO profile_connections(profile,connection) VALUES(1,1)");
  assert.deepEqual(await ids(corrected), [1, 2, 3, 5]);
  assert.deepEqual(await refs(shows), ["01", "02", "03"]);
  await db.query("UPDATE connections SET mode='direct' WHERE id=1");
  assert.deepEqual(await ids(corrected), []);
  assert.deepEqual(await refs(shows), []);
  await db.query("UPDATE connections SET mode='api' WHERE id=1");
  await db.query("UPDATE profile_connections SET enabled=false WHERE profile=1");
  assert.deepEqual(await ids(corrected), []);
  assert.deepEqual(await refs(shows), []);
});

test("catalog cursors preserve all authorized alternatives across the page boundary", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  await db.query("INSERT INTO playlists(owner,name) VALUES (1,'Catalog')");
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
    SELECT 1,n::text,'private','A (2025)','vod','Films','' FROM generate_series(1,211) n`);
  await db.query(
    "INSERT INTO playlist_items(playlist,media,title,kind,category,provider) SELECT 1,id,title,kind,category,provider FROM media",
  );
  const page = async (after: number) =>
    (await api(cookie, "library/matches", { kind: "vod", title: "A", year: 2025, after })).items;
  const first = await page(0);
  assert.equal(first.length, 200);
  const second = await page(first.at(-1).id);
  assert.deepEqual(
    [...first, ...second].map((v) => v.id),
    Array.from({ length: 211 }, (_, i) => i + 1),
  );
  await db.query("UPDATE media SET kind='radio',visible=false WHERE id<=25");
  await db.query("DELETE FROM media WHERE id IN (1,2)");
  const stats = await api(cookie, "overview");
  assert.deepEqual(stats.library, { vod: 186, radio: 23, live: 0, episode: 0 });
  await db.query("UPDATE playlist_items SET kind='radio'");
  assert.equal((await api(cookie, "playlists"))[0].radioOnly, true);
  await db.query("DELETE FROM playlist_items WHERE media>3");
  assert.equal((await api(cookie, "playlists"))[0].entries, 1);
  await db.query("DELETE FROM playlists");
  assert.deepEqual(await db.query("SELECT * FROM playlist_stats"), []);
});

test("global searches keep other libraries and late cursors during catalog cleanup", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  await db.query("INSERT INTO playlists(owner,name) VALUES (1,'Old'),(1,'Other')");
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
    SELECT 1,n::text,'private','Feature '||n,'vod','Films','' FROM generate_series(1,15) n`);
  await db.query(`INSERT INTO playlist_items(playlist,media,title,kind,category,provider)
    SELECT CASE WHEN id IN (1,3,11,15) THEN 2 ELSE 1 END,id,title,kind,category,provider FROM media`);
  await db.query(`INSERT INTO catalog_retired(playlist,kind,ids,entries)
    VALUES(1,'vod','{[2,3),[4,11),[12,15)}',11)`);
  const search = async (path: string) =>
    (await api(cookie, "library?q=Feature" + path)).items.map((m: { id: number }) => m.id);
  assert.deepEqual(await search(""), [1, 3, 11, 15]);
  assert.deepEqual(await search("&kind=vod&after=3"), [11, 15]);
  assert.deepEqual(await search("&kind=episode"), []);
  // The bounded probe must defer to the complete index once the other
  // library has more physical rows than the probe can hold.
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
    SELECT 1,n::text,'private','Feature '||n,'vod','Films','' FROM generate_series(16,1200) n`);
  assert.deepEqual(await search("%201200&kind=vod"), [1200]);
  assert.deepEqual(await search("&kind=vod&after=1198"), [1199, 1200]);
});

test("concurrent checks share one database read and stop waiting at the statement deadline", async (t) => {
  const { db, api, base } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  const lookup = { kind: "vod", title: "It", year: 2017 };
  const request = (signal?: AbortSignal) =>
    fetch(base + "/api/library/matches", {
      method: "POST",
      headers: { cookie, "x-nuvora": "1", "content-type": "application/json" },
      signal,
      body: JSON.stringify(lookup),
    });
  const readers = async () =>
    (
      await db.query<{ count: number }>(`SELECT count(*)::int AS count FROM pg_stat_activity
    WHERE datname=current_database() AND pid<>pg_backend_pid() AND state='active'
      AND wait_event_type='Lock' AND query LIKE '%catalog.matches%'`)
    )[0]?.count;
  async function waitFor(count: number, limit: number) {
    const end = performance.now() + limit;
    do {
      if ((await readers()) === count) return;
      await new Promise((resolve) => setTimeout(resolve, 20));
    } while (performance.now() < end);
    assert.equal(await readers(), count);
  }
  await db.transaction(async (q) => {
    await q("LOCK TABLE playlist_items IN ACCESS EXCLUSIVE MODE");
    const pending = Array.from({ length: 8 }, () => request());
    await waitFor(1, 1500);
    await new Promise((resolve) => setTimeout(resolve, 150));
    assert.equal(await readers(), 1);
    const responses = await Promise.all(pending);
    for (const response of responses) {
      assert.equal(response.status, 504);
      assert.deepEqual(await response.json(), { error: "Source check timed out" });
    }
  });
  await db.transaction(async (q) => {
    await q("LOCK TABLE playlist_items IN ACCESS EXCLUSIVE MODE");
    const controller = new AbortController();
    const pending = request(controller.signal);
    await waitFor(1, 1500);
    controller.abort();
    await assert.rejects(pending, { name: "AbortError" });
    await waitFor(0, 1700);
  });
  assert.deepEqual(await api(cookie, "library/matches", lookup), { items: [] });
  const counters = (await api(cookie, "overview")).sourceChecks;
  assert.equal(counters.shared, 7);
  assert.equal(counters.interrupted, 1);
  assert.equal(counters.timeouts, 1);
  assert.equal(counters.reads, 3);
  assert.ok(counters.poolWaitMs >= 0);
});

test("restricted schema upgrades backfill counts and searchable identities without pg_trgm", async () => {
  const db = new pg.Client({ connectionString: await privateDatabase() });
  const role = "catalog_" + token().slice(0, 12);
  await db.connect();
  try {
    await db.query("BEGIN");
    await db.query("CREATE ROLE " + role + " NOLOGIN");
    await db.query("GRANT CREATE ON SCHEMA public TO " + role);
    await db.query("SET LOCAL ROLE " + role);
    for (const sql of migrations) await db.query(sql);
    assert.equal(
      (await db.query("SELECT to_regclass('picker_titles') AS index")).rows[0].index,
      null,
    );
    await db.query("INSERT INTO profiles(id,name) VALUES (1,'Profile')");
    await db.query(
      "INSERT INTO connections(label,kind,secret,mode,expose,lan) VALUES ('Test','xtream','private','full',false,false)",
    );
    await db.query("INSERT INTO playlists(owner,name,connection) VALUES(1,'Large',1)");
    await db.query(
      "INSERT INTO playlist_shows(playlist,ref,title,code,category) VALUES (1,'42','Test','one','Test')",
    );
    await db.query(
      "INSERT INTO media(owner,fingerprint,address,title,kind,category,provider) VALUES (1,'legacy','private','It (2017)','vod','Test','')",
    );
    await db.query(
      "INSERT INTO playlist_items(playlist,media,title,kind,category,provider) SELECT 1,id,title,kind,category,provider FROM media",
    );
    const catalog = postgresMigrations[51];
    assert.ok(catalog, "Missing PostgreSQL migration 52");
    await db.query(catalog);
    const [row] = (
      await db.query(`SELECT s.items::int,s.shows::int, m.entries::int,
      catalog_key(i.title,i.provider,i.kind,i.season,i.episode) AS identity,
      length(t.series) AS series,to_regclass('channel_titles') AS optional
      FROM playlist_stats s JOIN playlist_items i USING (playlist)
      JOIN playlist_shows t USING(playlist) JOIN media_stats m ON m.owner=1`)
    ).rows;
    assert.deepEqual(row, {
      items: 1,
      shows: 1,
      entries: 1,
      identity: "name:it:2017",
      series: 64,
      optional: null,
    });
    const keys = async () =>
      (
        await db.query(
          `SELECT title,provider,catalog_show(title) AS show,catalog_key(title,provider,'vod',null,null) AS key
      FROM unnest($1::text[]) title CROSS JOIN unnest(ARRAY['','tmdb:123']) provider ORDER BY title,provider`,
          [
            [
              "It (2017)",
              "FOO 2 (1880)",
              "Film (1879)",
              "Fílm (2024)",
              "映画 (2025)",
              "Straße (2000)",
              "Movie [tt1234567] (2025)",
              "Film (2025) 4K",
              "Film   (2025)",
              "I".repeat(270) + " (2025)",
            ],
          ],
        )
      ).rows;
    const before = await keys();
    for (const migration of postgresMigrations.slice(52)) await db.query(migration);
    assert.deepEqual(await keys(), before);
    await db.query("DELETE FROM profiles WHERE id=1");
    for (const name of ["media_stats", "playlist_stats"])
      assert.deepEqual((await db.query("SELECT * FROM " + name)).rows, []);
  } finally {
    await db.query("ROLLBACK");
    await db.end();
  }
});

test("a profile publication lock does not stall existing sync reads or snapshot exports", async (t) => {
  const { db, api, base } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  const first = await api(cookie, "sync/snapshot");
  await db.transaction(async (q) => {
    await q("SELECT id FROM profiles WHERE id=1 FOR UPDATE");
    const headers = { cookie, "x-nuvora": "1", "content-type": "application/json" };
    const signal = AbortSignal.timeout(5000);
    const sync = await fetch(base + "/api/sync/snapshot", { headers, signal });
    assert.equal(sync.status, 200);
    assert.equal((await sync.json()).epoch, first.epoch);
    const backup = await fetch(base + "/api/backups", {
      method: "POST",
      headers,
      signal,
      body: JSON.stringify({ password: token(), sections: ["settings"], secrets: true }),
    });
    assert.equal(backup.status, 200);
    assert.ok((await backup.json()).name);
  });
});

test("guide and playlist search respect edits, literal punctuation, visibility and corrected times", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  await db.query("INSERT INTO playlists(owner,name) VALUES(1,'Channels')");
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,channel_name,channel_number)
    SELECT 1,n::text,'test','Original '||n,'live','Main',n::text,
      CASE WHEN n=4 THEN 'News !_%' END, CASE WHEN n=4 THEN 145 END FROM generate_series(1,520) n`);
  await db.query(`INSERT INTO playlist_items(playlist,media,title,kind,category,provider)
    SELECT 1,id,'Station '||id,kind,category,provider FROM media`);
  await db.query(`INSERT INTO programmes(playlist,channel,starts,ends,title,description)
    SELECT 1,id::text,2000,3000,'Daily News','' FROM media`);
  await db.query("INSERT INTO guide_settings(playlist,media,minutes) VALUES (1,520,-1)");
  const ids = (data: { items: { id: number }[] }) => data.items.map((r) => r.id);
  const get = (path: string) => api(cookie, path);
  for (const scope of ["", "&playlist=1"]) {
    for (const word of ["!", "%", "_", "145", "News"]) {
      assert.deepEqual(
        ids(await get("guide/channels?q=" + encodeURIComponent(word) + scope)),
        word === "145" ? [4, 145] : [4],
      );
    }
    assert.deepEqual(ids(await get("library?q=News" + scope)), [4]);
    assert.deepEqual(ids(await get("guide/search?q=Daily" + scope)), [
      520,
      ...Array.from({ length: 49 }, (_, i) => i + 1),
    ]);
    const page = await get("guide?start=2000&ordered=true&totals=true" + scope);
    assert.equal(page.total, 520);
    assert.equal(page.preceding, 0);
  }
  assert.equal((await get("me")).guideCountsVersion, 1);
  const counts = "guide/counts?anchor=120&position=120";
  await api("", counts, undefined, 401);
  await api(cookie, "guide/counts?position=120", undefined, 400);
  await api(cookie, counts + "&playlist=2", undefined, 409);
  await api(cookie, "guide/counts?anchor=120&position=121", undefined, 409);
  assert.deepEqual(await get(counts), { total: 520, preceding: 119 });
  let simultaneous: Promise<unknown[]> | undefined;
  await db.transaction(async (q) => {
    await q("LOCK TABLE hidden_channels IN ACCESS EXCLUSIVE MODE");
    simultaneous = Promise.all(Array.from({ length: 8 }, () => get(counts + "&group=Main")));
    const readers = async () =>
      (
        await db.query<{
          n: number;
        }>(`SELECT count(*)::int n FROM pg_stat_activity WHERE datname=current_database()
      AND state='active' AND wait_event_type='Lock' AND query LIKE '%WITH eligible AS%'`)
      )[0]?.n;
    for (let i = 0; i < 30 && !(await readers()); i++)
      await new Promise((resolve) => setTimeout(resolve, 25));
    await new Promise((resolve) => setTimeout(resolve, 100));
    assert.equal(await readers(), 1);
  });
  assert.deepEqual(await simultaneous, Array(8).fill({ total: 520, preceding: 119 }));
  assert.deepEqual(ids(await get("library?playlist=1&q=Original")), []);
  assert.equal(ids(await get("library?playlist=1&q=Station")).length, 50);
  await db.query("INSERT INTO hidden_channels(owner,media,name) VALUES(1,4,'Hidden')");
  assert.deepEqual(await get(counts + "&group=Main"), { total: 519, preceding: 118 });
  assert.deepEqual(ids(await get("guide/channels?q=News&playlist=1")), []);
  assert.equal((await get("guide?start=2000&ordered=true&totals=true&playlist=1")).total, 519);
  // A page of text hits can contain no visible or favorited channels.
  // Apply membership, visibility and user filters before the page limit.
  await db.query(
    "INSERT INTO hidden_channels(owner,media,name) SELECT 1,id,'Hidden '||id FROM media WHERE id<=100 AND id<>4",
  );
  await db.query("UPDATE media SET favorite=true WHERE id=520");
  assert.deepEqual(await get(counts + "&playlist=1&group=Main"), { total: 420, preceding: 19 });
  assert.deepEqual(await get("guide/counts?anchor=520&position=520&favorites=true"), {
    total: 1,
    preceding: 0,
  });
  await api(cookie, "guide/counts?anchor=4&position=4", undefined, 409);
  assert.deepEqual(
    ids(await get("guide/search?q=Daily%20News&afterStart=1940&afterChannel=520")),
    Array.from({ length: 50 }, (_, n) => n + 101),
  );
  await db.query("UPDATE media SET live_watched=id*2");
  for (const path of ["library?q=Original", "library?playlist=1&q=Station"]) {
    assert.deepEqual(ids(await get(path + "&kind=favorites")), [520]);
    const history = path + "&kind=liveHistory";
    const recent = await get(history);
    assert.equal(recent.items[0].id, 520);
    assert.equal(recent.next, 942);
    assert.equal((await get(history + "&after=" + recent.next)).items[0].id, 470);
    const first = await get(path);
    assert.deepEqual(
      ids(first),
      Array.from({ length: 50 }, (_, i) => 101 + i),
    );
    assert.equal(first.next, 150);
    assert.deepEqual(
      ids(await get(path + "&after=150")),
      Array.from({ length: 50 }, (_, i) => 151 + i),
    );
  }
  await db.query("UPDATE playlists SET enabled=false");
  assert.deepEqual(ids(await get("library?playlist=1&q=Station")), []);
  assert.equal((await get("guide?start=2000&ordered=true&totals=true&playlist=1")).total, 0);
});

test("personal M3U patches are revision-bound, preserve pins and guard incomplete searches", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const session = await api("", "login", account);
  assert.equal((await api(session, "me")).playlistDeltaVersion, 1);
  const rows = Array.from(
    { length: 5000 },
    (_, i) =>
      `#EXTINF:60 group-title="Demo",Film ${i} (2024)\nhttps://demo.invalid/movie/${i}.mp4\n`,
  );
  const uploaded = await api(session, "playlist-uploads", rows.join(""));
  const { id } = await api(session, "playlists", { name: "Test", upload: uploaded.upload });
  const path = "playlists/" + id + "/comparison";
  await api("", path, { revision: 1 }, 401);
  const info = await api(session, path, { revision: 1 });
  assert.equal(info.blocks.length, 5);
  assert.equal(info.blocks[0].lines, 2048);
  const common = "library?kind=vod&playlist=" + id + "&q=";
  const page = await api(session, common + "Film");
  const media = page.items[0].id;
  await api(session, "media/" + media + "/favorite", { favorite: true }, 200, "PUT");
  const unchanged = await api(session, path, { revision: 1, changes: [] });
  assert.equal(unchanged.processed, 5000);
  assert.equal((await api(session, path, { revision: 1 })).full, true);
  const frame = rows.slice(0, 1024).join("");
  function patch(content: string) {
    return api(session, path, {
      revision: 2,
      changes: [{ frame: 0, data: Buffer.from(content).toString("base64") }],
    });
  }
  assert.equal((await patch(frame.replace("Demo", "Group"))).full, true);
  assert.equal((await patch(frame.replace("movie/0", "movie/x"))).full, true);
  const title = frame.replace("Film 0", "Example");
  assert.equal((await patch(title)).processed, 5000);
  const selected = await api(session, "library/matches", {
    kind: "vod",
    title: "Example",
    year: 2024,
  });
  assert.equal(selected.items[0].id, media);
  const favorites = (await api(session, "library?kind=favorites")).items;
  const [pinned] = await db.query<{ title: string }>("SELECT title FROM media WHERE id=$1", [
    media,
  ]);
  assert.equal(pinned?.title, "Example (2024)");
  assert.equal(favorites[0].id, media);
  assert.equal(favorites[0].favorite, true);
  assert.equal((await db.query("SELECT 1 FROM upload_frames")).length, 0);
  assert.equal(
    (
      await db.query(
        "SELECT 1 FROM catalog_entries WHERE match_key IS DISTINCT FROM catalog_key(title,provider,kind,season,episode)",
      )
    ).length,
    0,
  );
  // Hold the queue entry in the future to test both states deterministically.
  await db.query(
    "INSERT INTO catalog_index_jobs(generation,trigram,due) SELECT generation,true,now()+interval '1 hour' FROM playlists WHERE id=$1",
    [id],
  );
  assert.equal((await api(session, common + "Film")).items.length, 50);
  assert.equal((await api(session, common + "Missing", undefined, 503)).code, "SEARCH_INDEXING");
  assert.equal(
    (await api(session, "library/matches", { kind: "vod", title: "Film 4999", year: 2024 })).items
      .length,
    1,
  );
  assert.equal(
    (await api(session, "library/versions?after=0&word=Missing", undefined, 503)).code,
    "SEARCH_INDEXING",
  );
  await db.query("DELETE FROM catalog_index_jobs");
  assert.deepEqual((await api(session, common + "Missing")).items, []);
  await db.query("UPDATE profile_access SET sources=false");
  await api(session, path, { revision: 3 }, 403);
});

test("Home merges authorized ranges and personal activity without repeating pins", async (t) => {
  const { db, api } = await rustInstallation(t);
  const login = { username: "admin", password: token() };
  await api("", "setup", login, 201);
  const cookie = await api("", "login", login);
  await db.query(
    "INSERT INTO connections(label,kind,secret,mode,expose,lan) VALUES('Fixture','xtream','private','api',true,false)",
  );
  await db.query("INSERT INTO profile_connections(profile,connection) VALUES(1,1)");
  await db.query(
    "INSERT INTO catalog_generations(id,connection,revision,movies,episodes,shows,high_slot) VALUES(-1,1,1,10,9,1,20)",
  );
  await db.query(
    "INSERT INTO playlists(owner,name,connection,generation) VALUES(1,'Fixture',1,-1)",
  );
  await db.query("INSERT INTO catalog_ranges VALUES(1,1,10,10),(1,11,20,30)");
  await db.query(`INSERT INTO catalog_entries(generation,slot,identity,address,title,kind,category,code,provider,ref)
   SELECT -1,n,sha256(n::text::bytea),'private','Title '||n,CASE WHEN n%2=1 THEN 'vod' ELSE 'episode' END,
   'Group',CASE WHEN n=19 THEN 'hidden' ELSE 'ok' END,'',CASE WHEN n=20 THEN 'series' END FROM generate_series(1,20)n`);
  await db.query("INSERT INTO lineup_selection VALUES(1,'vod',''),(1,'vod','ok')");
  await db.query("SELECT catalog_pin(1,48)");
  await db.query("UPDATE media SET favorite=true WHERE id=48");
  const recent = async () =>
    (await api(cookie, "home")).recent.map((row: { id: number }) => row.id);
  assert.deepEqual(await recent(), [48, 47, 46, 45, 44, 43, 42, 41, 20, 19]);
  assert.equal((await api(cookie, "home")).favorites[0].id, 48);
  await db.query("UPDATE profile_connections SET enabled=false");
  assert.deepEqual(await recent(), []);
  await db.query("UPDATE profile_connections SET enabled=true");
  await db.query("UPDATE playlists SET enabled=false");
  assert.deepEqual(await recent(), []);
});
