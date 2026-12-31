import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { permittedAddress } from "../packages/providers/transport.ts";
import { measure } from "./benchmark-postgres.ts";
import { benchmarkServer } from "./benchmark-server.ts";
import { token } from "./fixture-crypto.ts";

// The release server requires an explicitly permitted private address for LAN
// providers. Bind to this host only and refuse every other client.
const host = Object.values(networkInterfaces())
  .flat()
  .find(
    (x) =>
      x?.family === "IPv4" &&
      !x.internal &&
      permittedAddress(x.address, true) &&
      !permittedAddress(x.address, false),
  )?.address;
assert.ok(host, "A local private IPv4 interface is required");
const size = Number(process.argv[2] ?? 10000);
const kind = process.argv[3] ?? "m3u";
const old = process.argv.includes("--baseline");
const live = process.argv.includes("--live");
const duplicates = process.argv.includes("--duplicates");
assert.ok((!live && !duplicates) || (kind === "m3u" && !(live && duplicates)));
const exercise = process.argv.includes("--exercise");
const paged = ["jellyfin", "emby", "plex"].includes(kind);
assert.ok(paged || ["quick", "personal", "m3u"].includes(kind));
assert.ok(Number.isInteger(size) && size >= 2000 && size <= 1000000);
let updated = 0;
let problem = "";
let active = 0;
let peak = 0;
let pages = 0;
let cached = 0;
let downloads = 0;
let backoff = 0;
let retried = 0;
const title = (n: number) => `${n < updated ? "New" : "Film"} ${n} (2025)`;
function* playlist() {
  yield "#EXTM3U\n";
  for (let start = 0; start < size; start += 500) {
    let batch = "";
    for (let n = start; n < Math.min(size, start + 500); n++) {
      if (live && n < size - 1)
        batch += `#EXTINF:-1 tvg-id="channel${n}" group-title="News",${title(n)}\nhttps://media.invalid/live/${n}.ts\n`;
      else
        batch += `#EXTINF:60 group-title="Demo",${title(n)}\nhttps://media.invalid/movie/${n}.mp4\n`;
      if (duplicates && n % 5 === 0)
        batch += `#EXTINF:60 group-title="Extra",${title(n)}\nhttps://media.invalid/movie/${n}.mp4\n`;
    }
    yield batch;
  }
  if (problem === "truncated") yield "#EXTINF:60,Incomplete\n";
}
const fixture = createServer(async (req, res) => {
  if (req.socket.remoteAddress !== host || req.method !== "GET" || req.headers.cookie)
    return res.writeHead(403).end();
  const url = new URL(req.url ?? "/", "http://fixture.invalid");
  if (kind === "m3u") {
    downloads++;
    if (process.argv.includes("--share")) await new Promise((resolve) => setTimeout(resolve, 100));
    const tag = `"demo-${updated}-${problem}"`;
    res.setHeader("etag", tag);
    if (req.headers["if-none-match"] === tag) {
      cached++;
      return res.writeHead(304).end();
    }
    try {
      await pipeline(Readable.from(playlist()), res);
    } catch {
      res.destroy();
    }
    return;
  }
  if (url.pathname === "/library/sections")
    return res.end('<MediaContainer><Directory key="1" title="Films"/></MediaContainer>');
  if (!["/Items", "/emby/Users/media1/Items", "/library/sections/1/all"].includes(url.pathname))
    return res.writeHead(403).end();
  const plex = kind === "plex";
  const start = Number(url.searchParams.get(plex ? "X-Plex-Container-Start" : "StartIndex"));
  const limit = Number(url.searchParams.get(plex ? "X-Plex-Container-Size" : "Limit") ?? size);
  peak = Math.max(peak, ++active);
  pages++;
  await new Promise((resolve) => setTimeout(resolve, 10));
  active--;
  if (problem === "throttle" && !backoff) {
    backoff = Date.now();
    return res.writeHead(429, { "Retry-After": "1" }).end();
  }
  if (problem === "throttle" && !retried && limit === 100) retried = Date.now() - backoff;
  const count =
    problem === "truncated" && start
      ? 0
      : Math.min(limit, size - start, problem === "cap" ? 80 : size);
  const rows = Array.from({ length: count }, (_, i) => i + (problem === "repeat" ? 0 : start));
  if (plex) {
    return res.end(
      `<MediaContainer totalSize="${size}" size="${count}" offset="${start}">` +
        rows
          .map(
            (n) =>
              `<Video title="${title(n)}" ratingKey="${n}"><Media><Part key="/library/parts/${n}/film.mp4"/></Media></Video>`,
          )
          .join("") +
        "</MediaContainer>",
    );
  }
  return res.end(
    JSON.stringify({
      Items: rows.map((n) => ({ Id: "film" + n, Name: title(n), RunTimeTicks: 600000000 })),
      StartIndex: start,
      TotalRecordCount: size,
    }),
  );
});
const { app, db, headers, peakKiB } = await benchmarkServer("http://127.0.0.1:8787");
async function call(
  path: string,
  payload?: object,
  method = payload ? "POST" : "GET",
  status = 200,
) {
  const result = await app.inject({ url: "/api/" + path, headers, method, payload });
  assert.equal(
    result.statusCode,
    status,
    `${path} ${result.statusCode} ${result.statusCode === status ? "" : result.body.slice(0, 120)}`,
  );
  return result.body ? result.json() : null;
}
try {
  fixture.listen(0, host);
  await once(fixture, "listening");
  const at = fixture.address();
  assert.ok(at && typeof at !== "string");
  const url = `http://${host}:${at.port}`;
  const endpoint =
    kind === "m3u"
      ? { url }
      : kind === "plex"
        ? { url, key: token() }
        : { url, username: "media1", key: token() };
  const connection =
    paged || kind === "m3u"
      ? await call("admin/connections", {
          label: "Fixture",
          kind,
          endpoint,
          lan: true,
          profiles: [1],
          parts: live ? 3 : 2,
        })
      : null;
  if (exercise && kind === "personal") {
    await db.query(
      "INSERT INTO retained_activity(owner,content_ref,title,kind,favorite,seconds,completed) VALUES(1,repeat('a',64),'Prior provider','vod',true,0,false)",
    );
  }
  if (connection && process.argv.includes("--share")) {
    const second = await call("admin/connections", {
      label: "Independent",
      kind,
      endpoint,
      lan: true,
      profiles: [1],
      parts: 2,
    });
    await Promise.all(
      [connection, second].map((c) => call("admin/connections/" + c.id + "/refresh", {})),
    );
    assert.equal((await call("overview")).libraryImports.sharedReads, 1);
    if (kind === "m3u") assert.equal(downloads, 1);
    assert.equal(
      (await db.query("SELECT DISTINCT generation FROM playlists WHERE generation IS NOT NULL"))
        .length,
      2,
    );
    console.log("Verified independent catalogs from one in-flight provider read");
  }
  let list = 0;
  let revision = 1;
  async function refresh(status = 200) {
    if (connection) return call(`admin/connections/${connection.id}/refresh`, {}, "POST", status);
    if (list && kind === "personal" && process.argv.includes("--delta")) {
      const path = "playlists/" + list + "/comparison";
      const info = await call(path, { revision });
      assert.equal(info.blocks.length, Math.ceil(size / 1024));
      const changes = [];
      if (updated) {
        let first = "";
        let lines = 0;
        for (const chunk of playlist()) {
          first += chunk;
          lines += chunk.split("\n").length - 1;
          if (lines >= info.blocks[0].lines) break;
        }
        first = first.split("\n").slice(0, info.blocks[0].lines).join("\n") + "\n";
        const change = (source: string) => ({
          frame: 0,
          data: Buffer.from(source).toString("base64"),
        });
        if (exercise) {
          const unsafe = await call(path, {
            revision,
            changes: [change(first.replace("/movie/0.", "/movie/extra."))],
          });
          assert.equal(unsafe.full, true);
        }
        changes.push(change(first));
      }
      const saved = await call(path, { revision: revision++, changes });
      assert.equal(saved.processed, size);
      assert.equal(saved.skipped, 0);
      assert.ok(saved.handle);
      return;
    }
    const response = await fetch(
      app.base + "/api/" + (kind === "quick" ? "playlist" : "playlist-uploads"),
      {
        method: "POST",
        headers: { ...headers, "content-type": "text/plain" },
        body: Readable.from(playlist()),
        duplex: "half",
      } as unknown as RequestInit,
    );
    assert.equal(response.status, 200);
    const stats = await response.json();
    assert.equal(stats.processed, size);
    if (kind === "personal") {
      if (list)
        await call(`playlists/${list}`, { revision: revision++, upload: stats.upload }, "PUT");
      else list = (await call("playlists", { name: "Personal", upload: stats.upload })).id;
    }
  }
  await db.query("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
  const costs = async () => {
    const [row] = await db.query<{
      blocks: string;
      ms: string;
    }>(`SELECT coalesce(sum(temp_blks_written),0) blocks,
       coalesce(sum(total_exec_time),0) ms FROM pg_stat_statements
       WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database()) AND query LIKE '%/* playlist.publish */%'`);
    assert.ok(row);
    return { blocks: +row.blocks, ms: +row.ms };
  };
  const check = async () => {
    if (connection) assert.equal((await call("profile-playlists"))[0].entries, size);
    const titles = old
      ? "playlist_items"
      : "(SELECT title FROM playlist_items UNION ALL SELECT title FROM catalog_available) titles";
    const [total] = await db.query<{ n: number }>(`SELECT count(*)::int n FROM ${titles}`);
    assert.equal(total?.n, size);
    const [row] = await db.query<{ n: number }>(
      `SELECT count(*)::int n FROM ${titles} WHERE title LIKE 'New %'`,
    );
    assert.equal(row?.n, updated);
    if (live)
      assert.equal(
        (
          await db.query<{ n: number }>(
            "SELECT count(*)::int n FROM playlist_items WHERE kind='live'",
          )
        )[0]?.n,
        size - 1,
      );
    if (duplicates)
      assert.equal(
        (await db.query<{ n: number }>("SELECT count(*)::int n FROM catalog_alternates"))[0]?.n,
        Math.ceil(size / 5),
      );
  };
  for (const [i, label] of ["initial", "identical", "one change"].entries()) {
    if (process.argv.includes("--share") || (i > 0 && process.argv.includes("--initial-only")))
      break;
    updated = i === 2 ? 1 : 0;
    pages = 0;
    const before = await costs();
    await measure(kind + " " + label, () => refresh(), 1, 1);
    if (i === 0 && !old && size >= 100000 && kind !== "quick") {
      await measure(
        "background search remaining",
        async () => {
          const deadline = Date.now() + 120000;
          while ((await db.query("SELECT 1 FROM catalog_index_jobs LIMIT 1")).length) {
            assert.ok(Date.now() < deadline, "Search build timed out");
            await new Promise((resolve) => setTimeout(resolve, 80));
          }
        },
        1,
        1,
      );
      const metrics = (await call("overview")).libraryImports;
      assert.equal(metrics.indexFailures, 0);
    }
    const after = await costs();
    console.log({
      batchTempBlocks: after.blocks - before.blocks,
      batchMs: Math.round(after.ms - before.ms),
    });
    if (!old && kind === "personal") assert.equal(after.blocks, before.blocks);
    await check();
    const imports = (await call("overview")).libraryImports;
    console.log(
      JSON.stringify({ kind, size, label, pages, peak, cached, imports, peakKiB: await peakKiB() }),
    );
    if (!old && (connection || kind === "personal")) {
      if (i === 0) {
        if (connection) assert.equal(imports.added, size + (duplicates ? Math.ceil(size / 5) : 0));
        const [space] = await db.query<{ derived: string; catalog: string }>(`SELECT
          pg_total_relation_size('refresh_buckets')+pg_total_relation_size('unversioned_expansions')+coalesce((SELECT sum(coalesce(pg_column_size(feed_validator),0)+coalesce(pg_column_size(comparison),0)) FROM playlists),0) AS derived,
          pg_database_size(current_database())-pg_total_relation_size('playlist_stage') AS catalog`);
        assert.ok(space);
        const overhead = +space.derived / (+space.catalog - +space.derived);
        console.log({ refreshBytes: +space.derived, persistentOverhead: overhead });
        if (size >= 100000) assert.ok(overhead <= 0.1);
      }
      if (i === 1 && kind === "m3u" && !duplicates) assert.equal(cached, 1);
      if (i === 2 && connection) assert.equal(imports.modified, 1);
      if (paged) assert.equal(peak, 2);
    }
  }
  if (exercise && kind === "personal") {
    const retained = await db.query(
      "SELECT favorite FROM retained_activity WHERE owner=1 AND content_ref=repeat('a',64)",
    );
    assert.deepEqual(retained, [{ favorite: true }]);
    const [item] = await db.query<{ id: number }>(
      "SELECT id FROM catalog_available WHERE playlist=$1 AND title LIKE 'New %'",
      [list],
    );
    assert.ok(item);
    const overlap = await app.inject({
      url: "/api/playlist-uploads",
      method: "POST",
      headers: { ...headers, "content-type": "text/plain" },
      payload: "#EXTM3U\n#EXTINF:60,Second (2025)\nhttps://media.invalid/movie/0.mp4\n",
    });
    assert.equal(overlap.statusCode, 200);
    await call("playlists", { name: "Overlap", upload: overlap.json().upload });
    const members = await db.query<{ title: string }>(
      "SELECT title FROM playlist_items WHERE media=$1 ORDER BY playlist",
      [item.id],
    );
    assert.deepEqual(
      members.map((r) => r.title),
      [title(0), "Second (2025)"],
    );
    assert.equal(
      (await db.query("SELECT id FROM catalog_available WHERE id=$1", [item.id])).length,
      0,
    );
    console.log("Verified shared personal URL, distinct titles and stable media id");
  }
  if (exercise && connection) {
    for (const scenario of paged ? ["repeat", "truncated", "cap", "throttle"] : ["truncated"]) {
      problem = scenario;
      await refresh(["repeat", "truncated"].includes(problem) ? 502 : 200);
      await check();
    }
    if (paged) {
      assert.ok(retried >= 1000);
      assert.equal(peak, 2);
    }
    problem = "";
    for (const fraction of [0.01, 0.2]) {
      updated += Math.ceil(size * fraction);
      await measure(kind + " " + fraction, () => refresh(), 1, 1);
      await check();
    }
    assert.ok((await call("overview")).libraryImports.fallbacks.highChurn >= 1);
    console.log("Verified partial response rejection, paging limits and both change rates.");
  }
} finally {
  fixture.close();
  fixture.closeAllConnections();
  await app.close();
}
