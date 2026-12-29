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
