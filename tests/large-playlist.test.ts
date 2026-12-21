import assert from "node:assert/strict";
import test from "node:test";
import { connect } from "../packages/database/index.ts";
import { change } from "../server/playlists.ts";

test("bulk publication applies saved groups with existing planner statistics", async (t) => {
  const db = await connect();
  t.after(() => db.close());
  await db.query("INSERT INTO profiles(id,name) VALUES(1,'Fixture')");
  async function stage(token: string, count: number) {
    await db.query("INSERT INTO playlist_uploads(token,owner) VALUES($1,1)", [token]);
    await db.query(
      `INSERT INTO playlist_stage(upload, fingerprint, address, metadata)
       SELECT $1, $1 || n, 'synthetic', jsonb_build_object(
          'title','Fixture '||n, 'kind','live','group','Group '||(n%10),
          'providerId',n::text,'categoryId',(n%10)::text)
       FROM generate_series(1,$2::integer) n`,
      [token, count],
    );
  }
  await stage("existing", 100);
  await change(db, 1, undefined, { name: "Existing", upload: "existing" });
  await db.query("ANALYZE playlist_items, lineup, group_order");
  await stage("first", 10);
  const result = await change(db, 1, undefined, { name: "Second", upload: "first" });
  assert.ok(typeof result === "object" && "id" in result && typeof result.id === "number");
  const id = result.id;
  await db.query(
    "INSERT INTO lineup_selection(playlist,kind,code) VALUES ($1,'live',''),($1,'live','i:3')",
    [id],
  );
  await stage("large", 10000);
  await change(db, 1, id, { revision: 1, upload: "large" });
  const [counts] = await db.query(
    "SELECT count(*)::int AS total, count(*) FILTER(WHERE usable)::int AS visible FROM playlist_items WHERE playlist=$1",
    [id],
  );
  assert.deepEqual(counts, { total: 10000, visible: 1000 });
});
