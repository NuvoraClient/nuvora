import assert from "node:assert/strict";
import test from "node:test";
import { token } from "./fixture-crypto.ts";
import { rustInstallation } from "./rust-installation.ts";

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
