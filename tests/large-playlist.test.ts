import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { token } from "./fixture-crypto.ts";
import { rustInstallation } from "./rust-installation.ts";

// Count pages still waiting to be merged. This also clears the list, so only
// inspect it after exercising the actual import and search endpoints.
const pending = "SELECT gin_clean_pending_list('library_text')::int AS pages";

test("bulk publication applies saved groups with existing planner statistics", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  async function stage(count: number) {
    const id = token();
    await db.query("INSERT INTO playlist_uploads(token,owner) VALUES($1,1)", [id]);
    await db.query(
      `INSERT INTO playlist_stage(upload, fingerprint, address, metadata)
       SELECT $1, $1 || n, 'synthetic', jsonb_build_object(
          'title','Fixture '||n, 'kind','live','group','Group '||(n%10),
          'providerId',n::text,'categoryId',(n%10)::text)
       FROM generate_series(1,$2::integer) n`,
      [id, count],
    );
    return id;
  }
  await api(cookie, "playlists", { name: "Existing", upload: await stage(100) });
  await db.query("ANALYZE playlist_items, lineup, group_order");
  const result = await api(cookie, "playlists", { name: "Second", upload: await stage(10) });
  assert.ok(typeof result === "object" && "id" in result && typeof result.id === "number");
  const id = result.id;
  await db.query("ALTER TABLE media SET (autovacuum_enabled=false)");
  await db.query(
    "INSERT INTO lineup_selection(playlist,kind,code) VALUES ($1,'live',''),($1,'live','i:3')",
    [id],
  );
  await api(cookie, "playlists/" + id, { revision: 1, upload: await stage(10000) }, 200, "PUT");
  const [counts] = await db.query(
    "SELECT count(*)::int AS total, count(*) FILTER(WHERE usable)::int AS visible FROM playlist_items WHERE playlist=$1",
    [id],
  );
  assert.deepEqual(counts, { total: 10000, visible: 1000 });
  assert.deepEqual(await db.query(pending), [{ pages: 0 }]);
});

test("bulk import and restore merge pending search entries before autovacuum", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  await db.query("ALTER TABLE media SET (autovacuum_enabled=false)");
  const playlist = Array.from(
    { length: 5000 },
    (_, i) => `#EXTINF:-1,News ${i}\nhttps://media.invalid/live/${i}\n`,
  ).join("");
  assert.deepEqual(await api(cookie, "playlist", playlist), { processed: 5000, skipped: 0 });
  const rare = await api(cookie, "library?q=4999");
  assert.equal(rare.items.length, 1);
  assert.equal(rare.items[0].title, "News 4999");
  assert.equal((await api(cookie, "library?q=News")).next, 50);
  assert.equal((await api(cookie, "library?playlist=1&q=4999")).items[0].title, "News 4999");
  assert.equal(
    (await api(cookie, "guide/channels?playlist=1&q=4999")).items[0].channel,
    "News 4999",
  );
  assert.deepEqual(await db.query(pending), [{ pages: 0 }]);

  const password = token();
  const sections = ["settings"];
  const { name } = await api(cookie, "backups", { password, sections, secrets: true });
  const { review } = await api(cookie, "backups/preview", { name, password });
  await api(cookie, "backups/restore", { name, password, review, sections, replace: true });
  assert.equal((await api(cookie, "library?q=4999")).items[0].title, "News 4999");
  const list = (await api(cookie, "playlists"))[0].id;
  assert.equal(
    (await api(cookie, "library?playlist=" + list + "&q=4999")).items[0].title,
    "News 4999",
  );
  assert.deepEqual(await db.query(pending), [{ pages: 0 }]);
});

test("quick imports reuse global text until a named playlist needs independent titles", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  const source = (name: string) =>
    `#EXTINF:-1 group-title="${name} Group",${name} Channel\nhttps://media.invalid/live/1\n`;
  const hits = async (list: number, term: string, expected: number) => {
    for (const route of ["library", "guide/channels"]) {
      const result = await api(cookie, route + "?playlist=" + list + "&q=" + term);
      assert.equal(result.items.length, expected, route + " " + term);
    }
  };
  await api(cookie, "playlist", source("West"));
  const first = (await api(cookie, "playlists"))[0];
  assert.deepEqual(await db.query("SELECT uses_media_text FROM playlist_items"), [
    { uses_media_text: true },
  ]);
  const { upload } = await api(cookie, "playlist-uploads", source("East"));
  const second = await api(cookie, "playlists", { name: "Alternate", upload });
  await hits(first.id, "West", 1);
  await hits(first.id, "East", 0);
  await hits(second.id, "East", 1);
  await hits(second.id, "West", 0);
  await api(
    cookie,
    "playlists/" + first.id,
    { revision: first.revision, name: "Saved", enabled: true },
    200,
    "PUT",
  );
  assert.deepEqual(await db.query("SELECT media FROM playlist_items WHERE uses_media_text"), []);
  await api(cookie, "playlist", source("South"));
  assert.deepEqual(await db.query("SELECT count(*)::int AS files FROM media"), [{ files: 1 }]);
  await hits(first.id, "West", 1);
  await hits(first.id, "South", 0);
  await hits(second.id, "East", 1);
  const third = (await api(cookie, "playlists")).find((row: { quick: boolean }) => row.quick);
  await hits(third.id, "South", 1);
  await hits(third.id, "West", 0);
});

test("delegated PostgreSQL maintenance can analyze media without owning the index", async (t) => {
  const { db } = await rustInstallation(t);
  // A role with MAINTAIN can refresh estimates without owning the GIN index.
  const sql = await readFile(
    new URL("../server/src/sql/analyze-media.sql", import.meta.url),
    "utf8",
  );
  await db.transaction(async (query) => {
    await query("INSERT INTO profiles(id,name) VALUES(1,'Library')");
    await query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
        SELECT 1, n::text, 'synthetic', 'News '||n, 'live', 'Demo', n::text
        FROM generate_series(1,500) n`);
    await query("SET LOCAL ROLE pg_maintain");
    await query(sql);
    await query("RESET ROLE");
    const [result] = await query<{ pages: number }>(pending);
    assert.ok(result && result.pages > 0);
  });
});

test("global search pages original and edited titles once, respecting profile and channel visibility", async (t) => {
  const { db, api } = await rustInstallation(t);
  const account = { username: "admin", password: token() };
  await api("", "setup", account, 201);
  const cookie = await api("", "login", account);
  await db.query("INSERT INTO profiles(id,name) VALUES(2,'Other')");
  await db.query(
    `INSERT INTO media(id,owner,fingerprint,address,title,kind,category,provider,visible,channel_name,channel_number)
     SELECT n, CASE WHEN n=1 THEN 2 ELSE 1 END, n::text, 'synthetic', 'Common '||n,
       CASE WHEN n>10 THEN 'vod' ELSE 'live' END,
       CASE WHEN n=4 THEN 'Hidden' ELSE 'Demo' END, n::text, n<>2,
       CASE WHEN n=5 THEN 'Common Alternate' WHEN n=6 THEN 'Edited' END,
       CASE WHEN n=5 THEN 117 END
     FROM generate_series(1,105) n`,
  );
  await db.query(
    "INSERT INTO hidden_channels(owner,media,name) VALUES(1,3,'Common 3'),(1,NULL,'Hidden')",
  );
  const ids = (page: { items: { id: number }[] }) => page.items.map((item) => item.id);
  for (const q of ["Common", "Demo"]) {
    const first = await api(cookie, "library?q=" + q);
    assert.deepEqual(ids(first).slice(0, 5), [5, 6, 7, 8, 9]);
    assert.equal(first.next, 54);
    assert.equal(first.items[0].title, "117 · Common Alternate");
    assert.equal(first.items[1].title, "Edited");
    const second = await api(cookie, `library?q=${q}&after=${first.next}`);
    assert.equal(second.next, 104);
    const last = await api(cookie, `library?q=${q}&after=${second.next}`);
    assert.equal(last.next, null);
    assert.deepEqual(
      [...ids(first), ...ids(second), ...ids(last)],
      Array.from({ length: 101 }, (_, i) => i + 5),
    );
  }
  for (const q of ["Alternate", "117", "common%205"]) {
    assert.deepEqual(ids(await api(cookie, "library?q=" + q)), [5]);
  }
  assert.deepEqual(ids(await api(cookie, "library?q=Edited")), [6]);
  assert.deepEqual(await api(cookie, "library?q=Alternate&after=5"), { items: [], next: null });
  assert.deepEqual(await api(cookie, "library?q=missing"), { items: [], next: null });
});
