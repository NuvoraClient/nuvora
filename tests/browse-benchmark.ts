import assert from "node:assert/strict";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { digest, token } from "../server/security.ts";

const url = process.env.NUVORA_TEST_DATABASE_URL;
assert.ok(
  url && new URL(url).pathname.startsWith("/nuvora_bench_"),
  "Use a disposable nuvora_bench_ database",
);
const db = await connect(undefined, url);
const session = token();
const headers = { cookie: "nuvora=" + session };
const app = await createApp(db, { key: token() });
try {
  assert.deepEqual(await db.query("SELECT 1 FROM accounts LIMIT 1"), []);
  await db.query("INSERT INTO accounts(username,password,admin) VALUES('benchmark','unused',true)");
  await db.query("INSERT INTO profiles(id,name) VALUES(1,'Benchmark')");
  await db.query(
    "INSERT INTO profile_access(account,profile,settings,sources) VALUES(1,1,true,true)",
  );
  await db.query(
    "INSERT INTO sessions(account,profile,digest,expires,access_expires) VALUES(1,1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
    [digest(session)],
  );
  await db.query("INSERT INTO playlists(owner,name) VALUES(1,'Library')");
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
    SELECT 1,n::text,'private',CASE WHEN n=199999 THEN 'Special: Aurora' ELSE 'Title '||n END,
    CASE WHEN n<=200000 THEN 'vod' ELSE 'live' END,'Group '||(n%100),
    CASE WHEN n=200000 THEN 'tt1234567' ELSE '' END
    FROM generate_series(1,250000) AS n`);
  await db.query(
    "INSERT INTO playlist_items(playlist,media,title,kind,category,provider) SELECT 1,id,title,kind,category,provider FROM media",
  );
  await db.query(
    "INSERT INTO playlist_shows(playlist,ref,title,code,category) SELECT 1,n::text,'Series '||n,'1','Series' FROM generate_series(1,50000) AS n",
  );
  for (const table of ["media", "playlist_items", "playlist_shows", "playlists"])
    await db.query("VACUUM ANALYZE " + table);
  const query = db.query;
  let statements: [string, unknown[] | undefined][] = [];
  db.query = (sql, params) => {
    if (/^\s*(SELECT|WITH)/.test(sql)) statements.push([sql, params]);
    return query(sql, params);
  };
  for (const [path, size] of [
    ["library/versions?after=0&kind=vod&word=aurora&providers=tt1234567,imdb:tt1234567", 2],
    ["playlists/1/shows?kind=episode&q=aurora&provider=tmdb:123", 0],
    ["guide/playlists", 1],
    ["guide/groups", 50],
    ["guide/groups?playlist=1", 50],
    ["guide?ordered=true&totals=true&start=1", 12],
    ["guide?ordered=true&totals=true&start=1&playlist=1", 12],
    ["guide?ordered=true&totals=true&start=1&playlist=1&group=Group%2099", 12],
    ["library?kind=live", 50],
    ["guide?ordered=true&totals=true&start=1&playlist=1&after=225000", 12],
  ] as const) {
    const times = [];
    for (let i = 0; i < 4; i++) {
      statements = [];
      const start = performance.now();
      const response = await app.inject({ url: "/api/" + path, headers });
      times.push(performance.now() - start);
      assert.equal(response.statusCode, 200, response.body.slice(0, 120));
      const body = response.json();
      if (path.includes("after=225000")) {
        assert.equal(body.preceding, 25000);
        assert.equal(body.previous, 224988);
        assert.equal(body.items[0].id, 225001);
      }
      assert.equal((body.items ?? body.groups).length, size);
      if (path.includes("totals=true"))
        assert.equal(body.total, path.includes("group=") ? 500 : 50000);
    }
    console.log(path, Math.round(times.slice(1).sort((a, b) => a - b)[1]!), "ms");
    if (process.env.NUVORA_EXPLAIN === "1")
      for (const [sql, params] of statements.slice(2)) {
        const rows = await query<{ "QUERY PLAN": string }>(
          "EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) " + sql,
          params,
        );
        for (const row of rows)
          if (
            /Scan on |Index.*Scan|Execution Time|Buffers: shared|Rows Removed|temp read|Workers Launched/.test(
              row["QUERY PLAN"],
            )
          )
            console.log(row["QUERY PLAN"].trim().slice(0, 140));
      }
  }
} finally {
  await app.close();
}
