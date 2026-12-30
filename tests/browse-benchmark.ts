import assert from "node:assert/strict";
import { benchmarkServer } from "./benchmark-server.ts";

const { app, db, headers } = await benchmarkServer();
try {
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
  for (const [path, size] of [
    ["library/versions?after=0&kind=vod&word=aurora&providers=tt1234567,imdb:tt1234567", 2],
    ["playlists/1/shows?kind=episode&q=aurora&provider=tmdb:123", 0],
    ["library?q=Aurora", 1],
    ["library?kind=vod&q=Aurora", 1],
    ["library?q=Aurora&after=140000", 1],
    ["library?q=Missing", 0],
    ["library?q=Title", 50],
    ["library?kind=vod&playlist=1&q=Aurora", 1],
    ["library?playlist=1&q=Aurora", 1],
    ["library?playlist=1&q=Aurora&after=140000", 1],
    ["library?playlist=1&q=Missing", 0],
    ["library?kind=vod&playlist=1&q=Missing", 0],
    ["library?kind=vod&playlist=1&q=Title", 50],
    ["library?kind=live&playlist=1&q=249999", 1],
    ["guide/channels?q=249999", 1],
    ["guide/channels?q=249999&playlist=1", 1],
    ["guide/channels?q=Title&playlist=1", 50],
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
    const median = times.slice(1).sort((a, b) => a - b)[1];
    assert.ok(median !== undefined, "Missing search measurements");
    console.log(path, Math.round(median), "ms");
  }
} finally {
  await app.close();
}
