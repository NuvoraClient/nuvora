import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { once } from "node:events";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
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
const size = Number(process.argv[2] ?? 100000);
const profiles = Number(process.argv[3] ?? 1);
assert.ok(Number.isInteger(size) && size >= 10000 && size <= 1000000);
assert.ok([1, 2, 5].includes(profiles));
const copies = ["1", "true"].includes(process.env.NUVORA_CATALOG_V2 ?? "") ? 0 : profiles;
if (process.argv.includes("--verify")) {
  assert.equal(copies, 0, "--verify requires NUVORA_CATALOG_V2=1");
}
const shows = Math.floor(size / 10);
const movies = size - shows;
const secret = token();
const validators = process.argv.includes("--validators");
let conditional = 0;
let expanded = 0;
let lists = 0;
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
      await pipeline(Readable.from(catalog(action === "get_series")), res);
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

try {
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
    let done = false;
    await Promise.all([
      measuredRefresh("initial managed import").finally(() => {
        done = true;
      }),
      measure("picker during initial import", viewer, 16, 32000, 100, () => done),
    ]);
    await call(`playlists/${seed.id}`, { revision: 1 }, "DELETE");
  } else await measuredRefresh("initial managed import");
  const [space] = await db.query<{ derived: string; catalog: string }>(`SELECT
      pg_total_relation_size('refresh_buckets')+pg_total_relation_size('unversioned_expansions') AS derived,
      pg_database_size(current_database())-pg_total_relation_size('playlist_stage') AS catalog`);
  assert.ok(space);
  const overhead = Number(space.derived) / (Number(space.catalog) - Number(space.derived));
  console.log({ refreshBytes: Number(space.derived), persistentOverhead: overhead });
  if (size >= 100000)
    assert.ok(overhead <= 0.1, "Refresh records exceed 10% of the remaining database");
  console.log(
    JSON.stringify({
      sizes: await db.query(`SELECT relname,pg_relation_size(oid) AS bytes
    FROM pg_class WHERE relname IN ('catalog_matches','catalog_shows','catalog_series','playlist_text',
      'playlist_channel_titles','channel_titles','programme_start','media_stats','playlist_stats')
    ORDER BY relname`),
    }),
  );
  assert.equal(lists, 2);
  assert.equal(expanded, 0);
  assert.equal((await call("profile-playlists"))[0].entries, size);
  const playlist = (await call("profile-playlists?picker=1"))[0].id;
  const movie = async () => {
    const result = await match({ kind: "vod", title: "It", year: 2017, providers: ["tt1396484"] });
    assert.equal(result.items.length, 1);
    return result.items[0].id;
  };
  const selected = await movie();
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
  }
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
  await measure("first expansion", episode, 1, 1);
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
  await measure("unchanged managed refresh", refresh, 1, 1);
  assert.deepEqual(await seq(), before);
  assert.equal(lists, 4);
  assert.equal(conditional, validators ? 2 : 0);
  assert.equal(await episode(), pilot);
  assert.equal(expanded, 1);
  if (process.argv.includes("--changed")) {
    revision++;
    await measuredRefresh("changed managed refresh");
    assert.equal(lists, validators ? 7 : 6);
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
      let done = false;
      await Promise.all([
        refresh().finally(() => {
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
  if (copies === 0) {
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
    [size + 10, ...Array(profiles - 1 + Number(copies === 0)).fill(size)],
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
    await app.close();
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
      const upgraded = await rustProcess(process.cwd(), { NUVORA_CATALOG_V2: "1" });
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
        await republish();
        assert.equal(
          (await previous.query("SELECT count(DISTINCT generation)::int n FROM playlists")).rows[0]
            .n,
          1,
        );
        duplicate = true;
        rename = !rename;
        await republish();
        assert.equal(
          (await previous.query("SELECT count(*)::int n FROM lineup WHERE media=$1", [selected]))
            .rows[0].n,
          2,
        );
        console.log(
          "Verified downgrade, upgrade, stable favorite id and alternate category fallback",
        );
      } finally {
        await upgraded.close();
      }
    } finally {
      await previous.end();
    }
  }
} finally {
  fixture.close();
  fixture.closeAllConnections();
  await app.close();
}
