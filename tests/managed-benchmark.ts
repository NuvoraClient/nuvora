import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { once } from "node:events";
import { createReadStream, createWriteStream } from "node:fs";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { createServer } from "node:http";
import { networkInterfaces, tmpdir } from "node:os";
import { join } from "node:path";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { createGzip } from "node:zlib";
import pg from "pg";
import { permittedAddress } from "../packages/providers/transport.ts";
import { measure } from "./benchmark-postgres.ts";
import { benchmarkServer } from "./benchmark-server.ts";
import { decodeArchive, token } from "./fixture-crypto.ts";
import { disposable, rustProcess, serverBinary } from "./rust-process.ts";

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
const total = Number(process.argv[2] ?? 100000);
// Keep each provider feed within the normal import budget.
const catalogs = process.argv.includes("--recovery") && total > 1000000 ? 4 : 1;
const size = total / catalogs;
const profiles = Number(process.argv[3] ?? 1);
assert.ok(Number.isInteger(size) && size >= 10000 && size <= 1000000);
assert.ok([1, 2, 5].includes(profiles));
const convert = process.argv.includes("--convert");
const copies = 0;
const shows = Math.floor(size / 10);
const movies = size - shows;
const secret = token();
const validators = process.argv.includes("--validators");
const gzip = process.argv.includes("--gzip");
let conditional = 0;
let expanded = 0;
let lists = 0;
let sharing = false;
let rename = false;
let duplicate = false;
let revision = 1700000000;

function* catalog(series: boolean) {
  const count = series ? shows : movies;
  yield "[";
  for (let first = 1; first <= count; first += 500) {
    let batch = "";
    for (let n = first; n < first + 500 && n <= count; n++) {
      if (n !== 1) batch += ",";
      batch += JSON.stringify(
        series
          ? {
              name: `Series ${n}`,
              year: 2024,
              series_id: n,
              tmdb_id: 1000000 + n,
              category_id: 1,
              last_modified: n === 1 ? revision : 1700000000,
            }
          : {
              name:
                rename && n === 2
                  ? "Revised"
                  : n === movies
                    ? "It"
                    : (n % 10 === 0 ? "Star " : "Movie ") + n,
              year: n === movies ? 2017 : 2025,
              stream_id: n,
              category_id: 1,
              container_extension: "mp4",
            },
      );
    }
    yield batch;
  }
  if (duplicate && !series)
    yield ',{"name":"Second category","year":2017,"stream_id":' +
      movies +
      ',"category_id":2,"container_extension":"mp4"}';
  yield "]";
}

// Keep JSON generation off the timing client's event loop while measuring
// concurrent viewers. Otherwise a burst of synchronous stringify calls
// delays delivery of picker responses even when PostgreSQL is idle.
const files = await mkdtemp(join(tmpdir(), "nuvora-viewers-"));
let servingFiles = false;
async function prepareFiles() {
  for (const series of [false, true])
    await pipeline(Readable.from(catalog(series)), createWriteStream(join(files, String(series))));
  if (process.argv.includes("--sustained")) {
    rename = true;
    await pipeline(Readable.from(catalog(false)), createWriteStream(join(files, "revised")));
    rename = false;
  }
  servingFiles = true;
}
const fixture = createServer(async (req, res) => {
  if (req.socket.remoteAddress !== host || req.method !== "GET" || req.headers.cookie)
    return res.writeHead(403).end();
  const url = new URL(req.url ?? "/", "http://fixture.invalid");
  if (
    url.pathname === `/series/viewer/${secret}/103.mp4` ||
    url.pathname === `/movie/viewer/${secret}/${movies}.mp4`
  )
    return res.writeHead(200, { "content-type": "video/mp4" }).end("synthetic media");
  if (url.pathname !== "/player_api.php" || url.searchParams.get("password") !== secret)
    return res.writeHead(403).end();
  res.setHeader("content-type", "application/json");
  const action = url.searchParams.get("action");
  if (!action) return res.end(JSON.stringify({ user_info: { auth: 1, status: "Active" } }));
  if (action === "get_series_categories" || action === "get_vod_categories")
    return res.end(JSON.stringify([{ category_id: 1, category_name: "Demo" }]));
  if (action === "get_series" || action === "get_vod_streams") {
    lists++;
    if (sharing) await new Promise((resolve) => setTimeout(resolve, 100));
    if (validators) {
      const tag = JSON.stringify(action === "get_series" ? String(revision) : String(rename));
      res.setHeader("etag", tag);
      if (req.headers["if-none-match"] === tag) {
        conditional++;
        res.writeHead(304).end();
        return;
      }
    }
    try {
      const series = action === "get_series";
      const body = servingFiles
        ? createReadStream(join(files, !series && rename ? "revised" : String(series)))
        : Readable.from(catalog(series));
      if (gzip) {
        assert.equal(req.headers["accept-encoding"], "gzip");
        res.setHeader("content-encoding", "gzip");
        await pipeline(body, createGzip(), res);
      } else await pipeline(body, res);
    } catch {
      res.destroy();
    }
    return;
  }
  if (action === "get_series_info" && url.searchParams.get("series_id") === "1") {
    expanded++;
    return res.end(
      JSON.stringify({
        episodes: {
          "1": Array.from({ length: 10 }, (_, i) => ({
            id: 101 + i,
            episode_num: 1 + i,
            container_extension: "mp4",
            title: `Part ${i + 1}`,
          })),
        },
      }),
    );
  }
  res.writeHead(404).end();
});
const { app, db, headers, peakKiB } = await benchmarkServer("http://127.0.0.1:8787");
async function call(
  path: string,
  payload?: object,
  method = payload ? "POST" : "GET",
  status = 200,
) {
  const result = await app.inject({ url: `/api/${path}`, headers, method, payload });
  assert.equal(result.statusCode, status, `${path} ${result.statusCode}`);
  return result.body ? result.json() : null;
}
const match = (body: object) => call("library/matches", body);
async function play(id: number) {
  const slot = await call(`media/${id}/playback`, {}, "POST", 201);
  assert.ok(!slot.url.includes(secret));
  const response = await app.inject({ url: new URL(slot.url, app.base).pathname });
  assert.equal(response.statusCode, 200);
  assert.equal(response.body, "synthetic media");
  await call(`playback/${slot.playbackId}`, undefined, "DELETE", 204);
}

async function runBenchmark() {
  fixture.listen(0, host);
  await once(fixture, "listening");
  const at = fixture.address();
  assert.ok(at && typeof at !== "string");
  if (profiles > 1)
    await db.query(
      "INSERT INTO profiles(id,name) SELECT i,'Profile '||i FROM generate_series(2,$1::int) i",
      [profiles],
    );
  const options = {
    label: "Benchmark",
    kind: "xtream",
    lan: true,
    parts: 6,
    hours: 0,
    guideHours: 0,
    profiles: Array.from({ length: profiles }, (_, i) => i + 1),
    endpoint: { url: `http://${host}:${at.port}`, username: "viewer", password: secret },
  };
  const service = await call("admin/connections", options);
  const refresh = () => call(`admin/connections/${service.id}/refresh`, {});
  console.log(JSON.stringify({ movies, shows, profiles }));
  await db.query("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
  const counters = async () => {
    const [stats] = await db.query<{
      temp: string;
      wal: string;
      rows: string;
      bytes: string;
      elapsed: string;
    }>(`SELECT sum(temp_blks_written) temp,sum(wal_bytes) wal,sum(rows) AS rows,
        pg_database_size(current_database()) bytes,sum(total_exec_time) elapsed
        FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())`);
    assert.ok(stats);
    return stats;
  };
  async function measuredRefresh(label: string) {
    const previous = await counters();
    const maintenance = new Set<string>();
    let sample: Promise<void> | undefined;
    const sampler = setInterval(() => {
      sample = db
        .query<{ worker: string }>(
          "SELECT DISTINCT backend_type AS worker FROM pg_stat_activity WHERE datname=current_database() AND backend_type='autovacuum worker'",
        )
        .then((rows) => {
          for (const row of rows) maintenance.add(row.worker);
        })
        .catch(() => {
          maintenance.add("sampling unavailable");
        });
    }, 500);
    try {
      await measure(label, refresh, 1, 1);
    } finally {
      clearInterval(sampler);
      await sample;
    }
    const current = await counters();
    console.log(
      JSON.stringify({
        label,
        maintenance: [...maintenance],
        imports: (await call("overview")).libraryImports,
      }),
    );
    console.log({
      label,
      statementMs: Math.round(+current.elapsed - +previous.elapsed),
      temporaryBlocks: +current.temp - +previous.temp,
      walBytes: +current.wal - +previous.wal,
      statementRows: +current.rows - +previous.rows,
      databaseBytes: +current.bytes,
    });
  }
  if (process.argv.includes("--during-import")) {
    const source = await app.inject({
      url: "/api/playlist-uploads",
      method: "POST",
      headers: { ...headers, "content-type": "text/plain" },
      payload:
        "#EXTM3U\n#EXTINF:60,Example (2025)\nhttps://fixture.invalid/movie/1.mp4\n#EXTINF:60,Demo (2025) S01E03\nhttps://fixture.invalid/series/2.mp4\n",
    });
    assert.equal(source.statusCode, 200);
    const seed = await call("playlists", { name: "Viewer", upload: source.json().upload });
    const viewer = async (i: number) => {
      const request =
        i % 2 === 0
          ? { kind: "vod", title: "Example", year: 2025 }
          : { kind: "episode", title: "Demo", year: 2025, season: 1, episode: 3 };
      assert.equal((await match(request)).items.length, 1);
    };
    await viewer(0);
    await viewer(1);
    await prepareFiles();
    let done = false;
    await Promise.all([
      measuredRefresh("initial managed import").finally(() => {
        done = true;
      }),
      measure("picker during initial import", viewer, 16, 32000, 100, () => done),
    ]);
    servingFiles = false;
    await call(`playlists/${seed.id}`, { revision: 1 }, "DELETE");
  } else await measuredRefresh("initial managed import");
  const [space] = await db.query<{ derived: string; catalog: string }>(`SELECT
      pg_total_relation_size('refresh_buckets')+pg_total_relation_size('unversioned_expansions')+coalesce((SELECT sum(pg_column_size(feed_validator)) FROM playlists),0) AS derived,
      pg_database_size(current_database())-pg_total_relation_size('playlist_stage') AS catalog`);
  assert.ok(space);
  const overhead = Number(space.derived) / (Number(space.catalog) - Number(space.derived));
  console.log({ refreshBytes: Number(space.derived), persistentOverhead: overhead });
  if (size >= 100000)
    assert.ok(overhead <= 0.1, "Refresh records exceed 10% of the remaining database");
  console.log(
    JSON.stringify({
      indexes: await db.query(
        `SELECT substring(query FROM 'USING (.*)') AS definition,round(total_exec_time::numeric,2) AS ms FROM pg_stat_statements WHERE query LIKE 'CREATE %INDEX ON catalog_part_%' ORDER BY ms DESC`,
      ),
      sizes: await db.query(`SELECT relname,pg_relation_size(oid) AS bytes
    FROM pg_class WHERE relname IN ('catalog_matches','catalog_shows','catalog_series','playlist_text',
      'playlist_channel_titles','channel_titles','programme_start','media_stats','playlist_stats')
    ORDER BY relname`),
    }),
  );
  assert.equal(lists, 2);
  if (gzip) {
    const metrics = (await call("overview")).libraryImports;
    assert.ok(
      metrics.downloadBytes > 0 &&
        metrics.savedBytes > 0 &&
        metrics.decodedBytes > metrics.downloadBytes,
    );
  }
  assert.equal(expanded, 0);
  assert.equal((await call("profile-playlists"))[0].entries, size);
  const playlist = (await call("profile-playlists?picker=1"))[0].id;
  const movie = async () => {
    const result = await match({ kind: "vod", title: "It", year: 2017, providers: ["tt1396484"] });
    assert.equal(result.items.length, 1);
    return result.items[0].id;
  };
  const episode = async () => {
    const providers = ["tmdb:1000001"];
    const show = await match({ kind: "series", title: "Series 1", providers, playlist });
    assert.equal(show.items.length, 1);
    assert.equal(
      (await call(`playlists/${playlist}/shows/${show.items[0].ref}/episodes`, {})).episodes,
      10,
    );
    const result = await match({
      kind: "episode",
      title: "Series 1",
      season: 1,
      episode: 3,
      year: 2024,
      playlist,
      providers: ["tmdb:1000001:1:3"],
    });
    assert.equal(result.items.length, 1);
    return result.items[0].id;
  };

  if (process.argv.includes("--recovery")) {
    const password = token();
    const sections = ["library", "providers", "activity"];
    const selected = await movie();
    for (let i = 1; i < catalogs; i++) {
      const next = await call("admin/connections", { ...options, label: "Fixture " + i });
      await measure(
        "additional shared catalog",
        () => call(`admin/connections/${next.id}/refresh`, {}),
        1,
        1,
      );
    }
    console.log({ catalogs, total });
    await call(`media/${selected}/favorite`, { favorite: true }, "PUT");
    let name = "";
    await measure(
      "export profile",
      async () => {
        ({ name } = await call("backups", {
          username: "benchmark",
          password,
          sections,
          secrets: true,
        }));
      },
      1,
      1,
    );
    const file = await fetch(app.base + "/api/backups/" + name + "?download=1", { headers });
    assert.equal(file.status, 200);
    assert.match(file.headers.get("content-disposition") ?? "", /^attachment/);
    const bytes = Number(file.headers.get("content-length"));
    assert.ok(bytes > 0 && file.body);
    console.log({ bytes });
    const uploaded = await fetch(app.base + "/api/backups/uploads", {
      method: "POST",
      headers: { ...headers, "content-type": "text/plain", "content-length": String(bytes) },
      body: file.body,
      duplex: "half",
    } as RequestInit);
    assert.equal(uploaded.status, 200);
    const input = { ...(await uploaded.json()), password };
    let review = "";
    await measure(
      "preview upload",
      async () => {
        const preview = await call("backups/preview", input);
        assert.equal(preview.accounts[0].media, movies * catalogs);
        review = preview.review;
      },
      1,
      1,
    );
    await call(`media/${selected}/favorite`, { favorite: false }, "PUT");
    let recovery = "";
    await measure(
      "recover all and restore profile",
      async () => {
        ({ recovery } = await call("backups/restore", {
          ...input,
          review,
          sections,
          replace: true,
        }));
      },
      1,
      1,
    );
    const copy = await fetch(app.base + "/api/backups/" + recovery + "?download=1", { headers });
    assert.equal(copy.status, 200);
    const recoveryBytes = Number(copy.headers.get("content-length"));
    await copy.body?.cancel();
    assert.ok(recoveryBytes > bytes || profiles === 1);
    assert.equal((await call("home")).favorites.length, 1);
    assert.equal(
      (await call("profile-playlists")).reduce(
        (sum: number, row: { entries: number }) => sum + row.entries,
        0,
      ),
      total,
    );
    assert.equal(
      (await db.query("SELECT id FROM playlists WHERE generation IS NOT NULL")).length,
      (profiles - 1) * catalogs,
    );
    console.log({ recoveryBytes, peakKiB: await peakKiB(), database: await counters() });
    return;
  }
  if (process.argv.includes("--home")) {
    const home = async () => assert.equal((await call("home")).recent.length, 10);
    await home();
    const sample = async () => {
      const [row] = await db.query<{
        ms: string;
        temp: string;
        hits: string;
      }>(`SELECT sum(total_exec_time) ms,
        sum(temp_blks_written) temp,sum(shared_blks_hit) hits FROM pg_stat_statements
        WHERE query LIKE 'SELECT jsonb_build_object(%' AND query LIKE '%catalog_ranges%'`);
      assert.ok(row?.ms);
      return row;
    };
    let prev = await sample();
    const start = prev;
    const times: number[] = [];
    const n = process.argv.includes("--baseline") ? 3 : 30;
    await measure("Home API", home, 1, n);
    const end = await sample();
    for (let i = 0; i < n; i++) {
      prev = await sample();
      await home();
      const next = await sample();
      times.push(+next.ms - +prev.ms);
    }
    console.log({
      homeSqlP95: times.sort((a, b) => a - b)[Math.ceil(n * 0.95) - 1],
      hits: (+end.hits - +start.hits) / n,
      tempBlocks: +end.temp - +start.temp,
      peakKiB: await peakKiB(),
    });
    if (!process.argv.includes("--baseline")) assert.equal(+end.temp, +start.temp);
    return;
  }
  const selected = await movie();
  const duringIndex = process.argv.includes("--during-index");
  if (duringIndex) {
    assert.equal((await db.query("SELECT 1 FROM catalog_index_jobs")).length, 1);
    await measure("first expansion", episode, 1, 1);
    await play(await episode());
    await play(selected);
    assert.equal((await db.query("SELECT 1 FROM catalog_index_jobs")).length, 1);
  }
  if (size >= 100000 && !process.argv.includes("--baseline")) {
    await play(selected);
    const broad = await call("library?q=Movie&kind=vod");
    assert.equal(broad.items.length, 50);
    const path = "library?q=NoSuchMovie&kind=vod";
    const response = await fetch(app.base + "/api/" + path, { headers });
    if (response.status === 503) {
      assert.equal((await response.json()).code, "SEARCH_INDEXING");
      assert.equal(response.headers.get("retry-after"), "2");
    } else assert.equal(response.status, 200);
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
    assert.deepEqual((await call(path)).items, []);
    assert.equal((await call("overview")).libraryImports.indexFailures, 0);
  }
  if (convert) await call(`media/${selected}/favorite`, { favorite: true }, "PUT");
  if (process.argv.includes("--verify")) {
    const first = await call(`library?kind=vod&playlist=${playlist}`);
    assert.equal(first.items.length, 50);
    const second = await call(`library?kind=vod&after=${first.next}`);
    assert.ok(second.items[0].id > first.next);
    assert.equal((await call("home")).recent.length, 10);
    for (const path of [
      "library?q=Movie&kind=vod",
      `library?playlist=${playlist}&kind=vod&q=Movie`,
      "library/versions?after=0&kind=vod&word=Movie",
    ]) {
      assert.ok((await call(path)).items.length > 0, path);
    }
    assert.equal((await call(`media/${selected}`)).revision, 0);
    await call(`media/${selected}/favorite`, { favorite: true }, "PUT");
    assert.equal((await call("library?kind=favorites")).items[0].id, selected);
    const scope = `library?playlist=${playlist}&kind=vod`;
    for (const path of [scope, "library?kind=vod"]) {
      const prefix = await call(path + "&q=Movie");
      assert.equal(prefix.items.length, 50);
      const later = await call(path + "&q=Movie&after=" + prefix.next);
      assert.equal(later.items.length, 50);
      assert.ok(later.items[0].id > prefix.next);
      const pinned = await call(path + "&q=It");
      assert.equal(pinned.items.length, 1);
      assert.equal(pinned.items[0].id, selected);
      assert.equal(pinned.items[0].favorite, true);
      const rare = await call(path + "&q=Movie%208999");
      assert.equal(rare.items.length, 1);
      assert.match(rare.items[0].title, /Movie 8999\b/);
    }
  }
  if (!duringIndex) await measure("first expansion", episode, 1, 1);
  const costs = await db.query<{
    label: string | null;
    temp: string;
  }>(`SELECT substring(query from '/\\* ([a-z.]+) \\*/') AS label,
       split_part(ltrim(query),' ',1) AS operation,round(total_exec_time::numeric,2) AS ms,
       shared_blks_hit+shared_blks_read AS buffers,temp_blks_written AS temp
       FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())
         AND query ~ '/\\* (catalog\\.|playlist\\.(episodes|append) )'
       ORDER BY total_exec_time DESC`);
  console.log(JSON.stringify({ costs }));
  for (const label of ["playlist.episodes", "playlist.append"]) {
    const matching = costs.filter((cost) => cost.label === label);
    assert.ok(matching.length, `Missing statement statistics for ${label}`);
    for (const cost of matching)
      assert.equal(Number(cost.temp), 0, "Small appends should not spill large hash joins to disk");
  }
  assert.equal(expanded, 1);
  const pilot = await episode();
  await play(await movie());
  await play(pilot);
  await measure("managed movie", movie);
  await measure("managed episode", episode);
  const seq = async () =>
    Number(
      (await db.query<{ last_value: string }>("SELECT last_value FROM playlist_stage_seq_seq"))[0]
        ?.last_value,
    );
  const before = await seq();
  await measuredRefresh("unchanged managed refresh");
  const showSql = await readFile(
    new URL("../server/src/sql/matching-shows.sql", import.meta.url),
    "utf8",
  );
  const plan = await db.query<{ "QUERY PLAN": string }>(
    `EXPLAIN (ANALYZE,BUFFERS,TIMING OFF) ${showSql}`,
    [1, playlist, "", ["tmdb:1000001"], "Series 1"],
  );
  console.log({
    seriesScans: plan
      .map((row) => row["QUERY PLAN"].trim())
      .filter(
        (line) =>
          line.includes("Scan ") ||
          line.includes("temp written") ||
          line.startsWith("Execution Time"),
      ),
  });
  assert.deepEqual(await seq(), before);
  assert.equal(lists, 4);
  assert.equal(conditional, validators ? 2 : 0);
  assert.equal(await episode(), pilot);
  assert.equal(expanded, 1);
  if (process.argv.includes("--changed")) {
    revision++;
    await measuredRefresh("changed managed refresh");
    assert.equal(lists, 6);
    const staged = (await seq()) - before;
    assert.equal(staged, copies, "Only the changed series should be staged per profile");
    console.log(JSON.stringify({ staged }));
    await play(await movie());
    await measure("concurrent re-expansion", episode, 8, 8);
    assert.equal(expanded, 2);
    const mark = await seq();
    rename = true;
    await measuredRefresh("single movie change");
    console.log({ movieRows: (await seq()) - mark });
    assert.equal((await seq()) - mark, copies);
    await play(await movie());
    assert.equal((await match({ kind: "vod", title: "Revised", year: 2025 })).items.length, 1);
    if (process.argv.includes("--viewers")) {
      rename = false;
      await prepareFiles();
      let done = false;
      await Promise.all([
        (async () => {
          const rounds = process.argv.includes("--sustained") ? 9 : 1;
          for (let n = 0; n < rounds; n++) {
            rename = n % 2 === 1;
            await refresh();
          }
        })().finally(() => {
          done = true;
        }),
        measure(
          "managed movie and cached episode during refresh",
          async (i) => {
            if (i % 2 === 0) await movie();
            else await episode();
          },
          16,
          2400,
          100,
          () => done,
        ),
      ]);
      assert.equal(expanded, 2);
      if (process.argv.includes("--prepared")) {
        assert.ok(!validators, "Prepared responses must send the full body");
        const previous = await movie();
        const current = await episode();
        await measure("identical prebuilt Xtream", refresh, 1, 3);
        assert.equal(await movie(), previous);
        assert.equal(await episode(), current);
        assert.equal(expanded, 2);
        const start = performance.now();
        let bytes = 0;
        for (const series of [false, true])
          for (const chunk of catalog(series)) bytes += Buffer.byteLength(chunk);
        console.log({ generateOnlyMs: performance.now() - start, bytes });
      }
      servingFiles = false;
      assert.equal((await seq()) - mark, copies * 2);
      assert.equal((await match({ kind: "vod", title: "Revised", year: 2025 })).items.length, 0);
    }
    // Repeat both small edits after the initial publication and its background
    // maintenance. Keep the original observations in the output as well.
    if (process.argv.includes("--repeat")) {
      for (let i = 1; i <= 3; i++) {
        const start = await seq();
        revision++;
        await measuredRefresh(`repeat ${i} series`);
        assert.equal((await seq()) - start, copies);
        await episode();
        assert.equal(expanded, 2 + i);
        const prior = await seq();
        rename = !rename;
        await measuredRefresh(`repeat ${i} movie`);
        assert.equal((await seq()) - prior, copies);
        assert.equal(
          (await match({ kind: "vod", title: "Revised", year: 2025 })).items.length,
          Number(rename),
        );
        await episode();
        assert.equal(expanded, 2 + i);
      }
    }
  }
  if (!convert) {
    const other = profiles + 1;
    await db.query("INSERT INTO profiles(id,name) VALUES($1,'Additional')", [other]);
    const reads = lists;
    await measure(
      "grant existing catalog",
      async () => {
        await call(
          `admin/connections/${service.id}`,
          { ...options, revision: 1, profiles: [...options.profiles, other] },
          "PUT",
        );
      },
      1,
      1,
    );
    assert.equal(lists, reads);
    const [linked] = await db.query<{ n: number }>(
      "SELECT count(DISTINCT generation)::int n FROM playlists WHERE generation IS NOT NULL",
    );
    assert.equal(linked?.n, 1);
    const [foreign] = await db.query<{ id: number }>(
      "SELECT min(lo+delta)::int id FROM catalog_ranges r JOIN playlists p ON r.playlist=p.id WHERE owner=$1",
      [other],
    );
    assert.ok(foreign?.id);
    await call(`media/${foreign.id}`, undefined, "GET", 404);
    assert.equal((await db.query("SELECT id FROM media WHERE id=$1", [foreign.id])).length, 0);
  }
  const totals = await db.query<{ entries: number }>(
    `SELECT (coalesce(items,0)+coalesce(g.shows,s.shows,0)+coalesce(g.movies+g.episodes,0)-(SELECT count(*) FROM catalog_pins WHERE playlist=p.id))::int AS entries FROM playlist_stats s RIGHT JOIN playlists p ON s.playlist=p.id LEFT JOIN catalog_generations g ON g.id=p.generation ORDER BY p.id`,
  );
  assert.deepEqual(
    totals.map((t) => t.entries),
    [size + 10, ...Array(profiles - 1 + Number(!convert)).fill(size)],
  );
  console.log(
    JSON.stringify({
      expanded,
      lists,
      peakServerKiB: await peakKiB(),
      sourceChecks: (await call("overview")).sourceChecks,
    }),
  );
  if (process.argv.includes("--verify")) {
    const password = token();
    const { name } = await call("backups", {
      username: "benchmark",
      password,
      secrets: true,
      sections: ["library", "providers", "activity"],
    });
    const archive = await decodeArchive((await call(`backups/${name}`)).file, password);
    const tables = archive.accounts[0]?.tables;
    assert.equal(tables?.media?.length, movies + 10);
    assert.equal(tables?.playlist_items?.length, movies + 10);
    assert.equal(tables?.lineup?.length, movies + 10);
    assert.equal(tables?.playlist_shows?.length, shows);
    const preview = await call("backups/preview", { name, password });
    assert.equal(preview.accounts[0].media, movies + 10);
    await call("backups/restore", {
      name,
      password,
      review: preview.review,
      sections: ["library", "providers", "activity"],
      replace: false,
    });
    const assigned = async () =>
      db.query<{ owner: number }>(
        "SELECT owner FROM playlists WHERE generation IS NOT NULL ORDER BY owner",
      );
    // Merging the active profile must leave every other assignment compact.
    assert.deepEqual(
      (await assigned()).map((r) => r.owner),
      Array.from({ length: profiles }, (_, i) => i + 2),
    );
    await refresh();
    assert.equal((await assigned()).length, profiles + 1);
    assert.equal(
      (
        await db.query<{ favorite: boolean }>("SELECT favorite FROM media WHERE id=$1", [selected])
      )[0]?.favorite,
      true,
    );
  }
  if (process.argv.includes("--share")) {
    const pair = await Promise.all(
      ["Second", "Third"].map((label) => call("admin/connections", { ...options, label })),
    );
    sharing = true;
    for (let run = 0; run < 2; run++) {
      const before: number = lists;
      await Promise.all(pair.map((s) => call(`admin/connections/${s.id}/refresh`, {})));
      assert.equal(
        lists - before,
        2,
        "One movie list and one series list per simultaneous refresh",
      );
      const [row] = await db.query<{ catalogs: number; assignments: number }>(
        "SELECT count(DISTINCT generation)::int catalogs, count(*)::int assignments FROM playlists WHERE connection=ANY($1::int[]) AND generation IS NOT NULL",
        [pair.map((s) => s.id)],
      );
      assert.equal(row?.catalogs, 2);
      assert.equal(row?.assignments, 2 * profiles);
    }
    sharing = false;
  }
  if (process.argv.includes("--restart-index")) {
    await app.close();
    const db = new pg.Client({ connectionString: disposable() });
    await db.connect();
    try {
      const oid = async () =>
        (
          await db.query(
            "SELECT indexrelid FROM pg_index i JOIN pg_class c ON c.oid=indexrelid JOIN pg_am a ON a.oid=c.relam WHERE a.amname='gin' AND indrelid IN(SELECT inhrelid FROM pg_inherits WHERE inhparent='catalog_entries'::regclass) ORDER BY indexrelid",
          )
        ).rows;
      const existing = await oid();
      execFileSync(serverBinary(), ["rollback-search"]);
      assert.deepEqual(await oid(), existing);
      const restart = await rustProcess(process.cwd(), {});
      try {
        assert.deepEqual(await oid(), existing);
      } finally {
        await restart.close();
      }
      const { generation } = (
        await db.query("SELECT generation FROM playlists WHERE id=$1", [playlist])
      ).rows[0];
      assert.ok(Number.isSafeInteger(generation) && generation > 0);
      await db.query("DROP INDEX catalog_search_" + generation + "_text");
      await db.query("INSERT INTO catalog_index_jobs(generation,trigram) VALUES($1,true)", [
        generation,
      ]);
      const resumed = await rustProcess(process.cwd(), {});
      try {
        const deadline = Date.now() + 60000;
        while ((await db.query("SELECT 1 FROM catalog_index_jobs")).rowCount) {
          assert.ok(Date.now() < deadline);
          await new Promise((resolve) => setTimeout(resolve, 80));
        }
        assert.equal((await oid()).length, existing.length);
        const found = await fetch(resumed.base + "/api/library?q=Movie&kind=vod", { headers });
        assert.equal(found.status, 200);
        assert.equal((await found.json()).items.length, 50);
        console.log("Verified partition index reuse on rollback and background build recovery");
      } finally {
        await resumed.close();
      }
    } finally {
      await db.end();
    }
  }
  if (convert || process.argv.includes("--verify")) {
    await app.close();
    if (process.argv.includes("--verify")) {
      const db = new pg.Client({ connectionString: disposable() });
      await db.connect();
      try {
        const generations = async () =>
          (await db.query("SELECT id,generation FROM playlists ORDER BY id")).rows;
        const assignments = await generations();
        assert.ok(assignments.some((row) => row.generation != null));
        const reads = lists;
        execFileSync(serverBinary(), ["rollback-keys"]);
        assert.equal((await db.query("SELECT max(version) n FROM migrations")).rows[0].n, 57);
        assert.deepEqual(await generations(), assignments);
        const updated = await rustProcess(process.cwd(), {});
        try {
          assert.deepEqual(await generations(), assignments);
          const match = await fetch(updated.base + "/api/library/matches", {
            method: "POST",
            headers: { ...headers, "content-type": "application/json" },
            body: JSON.stringify({ kind: "vod", title: "Revised", year: 2025, playlist }),
          });
          assert.equal(match.status, 200);
          assert.equal((await match.json()).items.length, rename ? 1 : 0);
          const index = await db.query(
            "SELECT indexdef FROM pg_indexes WHERE indexname='catalog_entries_generation_catalog_key_idx'",
          );
          assert.match(index.rows[0].indexdef, /COLLATE "C"/);
          assert.equal(lists, reads);
        } finally {
          await updated.close();
        }
      } finally {
        await db.end();
      }
    }
    execFileSync(serverBinary(), ["rollback-storage"]);
    const previous = new pg.Client({ connectionString: disposable() });
    await previous.connect();
    try {
      assert.equal((await previous.query("SELECT max(version) n FROM migrations")).rows[0].n, 54);
      assert.equal(
        (await previous.query("SELECT favorite FROM media WHERE id=$1 AND owner=1", [selected]))
          .rows[0].favorite,
        true,
      );
      assert.equal(
        (
          await previous.query("SELECT count(*)::int n FROM playlist_items WHERE playlist=$1", [
            playlist,
          ])
        ).rows[0].n,
        movies + 10,
      );
      const oldMovie = (
        await previous.query(
          "SELECT media FROM playlist_items WHERE playlist=$1 AND kind='vod' AND media<>$2 ORDER BY media LIMIT 1",
          [playlist, selected],
        )
      ).rows[0].media;
      const diskBytes = async () =>
        Number(
          (await previous.query("SELECT pg_database_size(current_database()) AS bytes")).rows[0]
            .bytes,
        );
      const oldBytes = await diskBytes();
      const beforeUpgrade = lists;
      const started = performance.now();
      const upgraded = await rustProcess(process.cwd(), {});
      const waitForJob = async (attempts: number) => {
        const deadline = Date.now() + (convert ? 1200000 : 120000);
        while (Date.now() < deadline) {
          const job = (
            await previous.query(
              "SELECT state,attempts,hours FROM catalog_jobs j JOIN connections c ON c.id=j.connection WHERE j.connection=$1",
              [service.id],
            )
          ).rows[0];
          assert.equal(job.hours, 0);
          if (job.state === "done" && job.attempts === attempts) return;
          assert.ok(["queued", "running"].includes(job.state), JSON.stringify(job));
          await new Promise((resolve) => setTimeout(resolve, 100));
        }
        assert.fail("Automatic catalog conversion timed out");
      };
      try {
        const republish = async () => {
          const result = await fetch(
            upgraded.base + `/api/admin/connections/${service.id}/refresh`,
            {
              method: "POST",
              headers: { ...headers, "content-type": "application/json" },
              body: "{}",
            },
          );
          assert.equal(result.status, 200, await result.text());
          assert.equal(
            (await previous.query("SELECT favorite FROM media WHERE id=$1", [selected])).rows[0]
              .favorite,
            true,
          );
        };
        await waitForJob(1);
        assert.equal(lists, beforeUpgrade + 2);
        const replacementMs = Math.round(performance.now() - started);
        const pending = async () =>
          (await previous.query("SELECT coalesce(sum(entries),0)::int n FROM catalog_retired"))
            .rows[0].n;
        const outstanding = await pending();
        const publishedBytes = await diskBytes();
        console.log({ oldBytes, publishedBytes });
        const check = await fetch(upgraded.base + "/api/overview", { headers });
        assert.equal(check.status, 200);
        const stats = await check.json();
        assert.ok(
          stats.libraryImports.mappedEntries < movies,
          JSON.stringify({ mapped: stats.libraryImports.mappedEntries, outstanding, movies }),
        );
        console.log({ replacementMs, outstanding, mapped: stats.libraryImports.mappedEntries });
        assert.equal(
          (await previous.query("SELECT 1 FROM current_media WHERE id=$1", [oldMovie])).rowCount,
          0,
        );
        const stale = await fetch(upgraded.base + "/api/media/" + oldMovie, { headers });
        assert.equal(stale.status, 404);
        const active = await fetch(upgraded.base + "/api/media/" + selected, { headers });
        assert.equal(active.status, 200);
        const page = await fetch(upgraded.base + "/api/profile-playlists", { headers });
        assert.equal(page.status, 200);
        assert.equal(
          (await page.json()).find((p: { id: number }) => p.id === playlist).entries,
          size + 10,
        );
        if (process.argv.includes("--cleanup")) {
          await measure(
            "picker while old rows are queued",
            async (i) => {
              const query =
                i % 2 === 0
                  ? { kind: "vod", title: "It", year: 2017, playlist }
                  : {
                      kind: "episode",
                      title: "Series 1",
                      year: 2024,
                      season: 1,
                      episode: 3,
                      providers: ["tmdb:1000001:1:3"],
                      playlist,
                    };
              const response = await fetch(upgraded.base + "/api/library/matches", {
                method: "POST",
                headers: { ...headers, "content-type": "application/json" },
                body: JSON.stringify(query),
              });
              assert.equal(response.status, 200);
              const { items } = await response.json();
              assert.equal(items.length, 1);
              if (i % 2 === 0) assert.equal(items[0].id, selected);
            },
            16,
            96,
          );
          const searchStarted = performance.now();
          const found = await fetch(
            upgraded.base + "/api/library?kind=vod&q=Movie&playlist=" + playlist,
            { headers },
          );
          assert.equal(found.status, 200);
          const entries = (await found.json()).items as { id: number }[];
          const queuedSearchMs = performance.now() - searchStarted;
          async function searchReady(path: string) {
            const deadline = Date.now() + 120000;
            while (true) {
              const response = await fetch(upgraded.base + path, { headers });
              if (response.status === 200) return (await response.json()).items;
              assert.equal(response.status, 503);
              assert.equal((await response.json()).code, "SEARCH_INDEXING");
              assert.ok(Date.now() < deadline);
              await new Promise((resolve) =>
                setTimeout(resolve, Number(response.headers.get("retry-after")) * 1000),
              );
            }
          }
          const saved = await searchReady("/api/library?kind=vod&q=It&playlist=" + playlist);
          assert.equal(saved.length, 1);
          assert.equal(saved[0].id, selected);
          assert.equal(saved[0].favorite, true);
          console.log({
            queuedSearchMs,
            queuedFavoriteMs: performance.now() - searchStarted - queuedSearchMs,
          });
          assert.equal(entries.length, 50);
          assert.ok(entries.every((entry) => entry.id !== oldMovie));
          const globalStart = performance.now();
          const global = await fetch(upgraded.base + "/api/library?kind=vod&q=Movie", { headers });
          assert.equal(global.status, 200);
          const results = (await global.json()).items as { id: number }[];
          assert.deepEqual(
            results.map((r) => r.id),
            entries.map((r) => r.id),
          );
          const globalMs = performance.now() - globalStart;
          const matches = await searchReady("/api/library?kind=vod&q=It");
          assert.equal(matches.length, 1);
          assert.equal(matches[0].id, selected);
          assert.equal(matches[0].favorite, true);
          console.log({ globalMs, retainedMs: performance.now() - globalStart - globalMs });
          const before = await previous.query(
            "SELECT sum(wal_bytes)::bigint AS wal,sum(temp_blks_written)::bigint AS temp FROM pg_stat_statements",
          );
          await measure(
            "retired catalog cleanup",
            async () => {
              const deadline = Date.now() + Math.max(300000, profiles * 120000);
              while (await pending()) {
                assert.ok(Date.now() < deadline, "Background cleanup did not finish");
                await new Promise((resolve) => setTimeout(resolve, 100));
              }
            },
            1,
            1,
          );
          const after = await previous.query(
            "SELECT sum(wal_bytes)::bigint AS wal,sum(temp_blks_written)::bigint AS temp FROM pg_stat_statements",
          );
          console.log({
            afterCleanupBytes: await diskBytes(),
            cleanupWal: after.rows[0].wal - before.rows[0].wal,
            cleanupTemp: after.rows[0].temp - before.rows[0].temp,
          });
          assert.equal(
            (await previous.query("SELECT 1 FROM media WHERE id=$1", [oldMovie])).rowCount,
            0,
          );
          assert.equal(
            (await previous.query("SELECT favorite FROM media WHERE id=$1", [selected])).rows[0]
              .favorite,
            true,
          );
        }
        assert.equal(
          (await previous.query("SELECT count(DISTINCT generation)::int n FROM playlists")).rows[0]
            .n,
          1,
        );
        if (!convert) {
          const previousRequests = lists;
          duplicate = true;
          rename = !rename;
          await republish();
          // A changed section may need a full parse, but never a second
          // download of the same 200 response.
          assert.ok(lists - previousRequests <= (validators ? 3 : 2));
          assert.equal(
            (await previous.query("SELECT count(*)::int n FROM lineup WHERE media=$1", [selected]))
              .rows[0].n,
            2,
          );
          console.log("Verified downgrade, upgrade, stable favorite id and alternate categories");
          assert.equal(
            (await previous.query("SELECT count(*)::int AS n FROM catalog_alternates")).rows[0].n,
            1,
          );
          duplicate = false;
          rename = !rename;
          await republish();
          assert.equal(
            (await previous.query("SELECT count(*)::int n FROM lineup WHERE media=$1", [selected]))
              .rows[0].n,
            1,
          );
        } else {
          assert.equal(
            (
              await previous.query(
                "SELECT count(*)::int AS n FROM playlists WHERE generation IS NOT NULL",
              )
            ).rows[0].n,
            profiles,
          );
          assert.equal(
            (await previous.query("SELECT favorite FROM media WHERE id=$1", [selected])).rows[0]
              .favorite,
            true,
          );
        }
      } finally {
        await upgraded.close();
      }
      const afterUpgrade = lists;
      const restarted = await rustProcess(process.cwd(), {});
      try {
        await waitForJob(1);
        await new Promise((resolve) => setTimeout(resolve, 300));
        assert.equal(lists, afterUpgrade);
      } finally {
        await restarted.close();
      }
      await previous.query(
        "UPDATE catalog_jobs SET state='running',due=now() WHERE connection=$1",
        [service.id],
      );
      await previous.query("UPDATE connections SET lease=now()+interval '1 hour' WHERE id=$1", [
        service.id,
      ]);
      const resumed = await rustProcess(process.cwd(), {});
      try {
        await waitForJob(2);
        assert.equal(lists, afterUpgrade + 2);
        console.log(
          "Verified automatic update with scheduling disabled, restart and interrupted job recovery",
        );
      } finally {
        await resumed.close();
      }
    } finally {
      await previous.end();
    }
  }
}
try {
  await runBenchmark();
} finally {
  fixture.close();
  fixture.closeAllConnections();
  await rm(files, { recursive: true, force: true });
  await app.close();
}
