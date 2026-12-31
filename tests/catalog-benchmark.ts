import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { measure, ms, samples } from "./benchmark-postgres.ts";
import { benchmarkServer } from "./benchmark-server.ts";
import { token, vault } from "./fixture-crypto.ts";

// Run only via rust-postgres.sh. No media requests or operator credentials.
const total = Number(process.argv[2] ?? 100000);
const lists = Number(process.argv[3] ?? 1);
assert.ok(Number.isInteger(total) && total >= 10000 && total <= 2600000);
assert.ok(Number.isInteger(lists) && lists >= 1 && lists <= 3);
const { app, db, headers } = await benchmarkServer();
const q = db.query;
const address = "https://media.invalid/catalog/sample.mp4";
const cipher = vault(process.env.NUVORA_MEDIA_KEY ?? "");
const media = cipher.seal(address);

async function seed(list: number, size: number) {
  const shows = Math.floor(size / 9);
  const movies = size - 2 * shows;
  await q(
    "INSERT INTO connections(label,kind,secret,mode,expose,lan) VALUES ('Fixture','xtream',$1,'api',true,false)",
    [
      cipher.seal(
        JSON.stringify({
          url: "https://example.invalid",
          username: "fixture",
          password: "fixture",
        }),
      ),
    ],
  );
  await q("INSERT INTO profile_connections(profile,connection) VALUES (1,$1)", [list]);
  await q(
    "INSERT INTO playlists(owner,name,connection,parts,canonical_search) VALUES (1,'List '||$1::int,$1,6,$2)",
    [list, process.argv.includes("--mixed-search") && list > 1],
  );
  await q(
    `WITH saved AS (
   INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
   SELECT 1,$1::int||'/'||n,$2,
    CASE WHEN n=$3 THEN 'It (2017)' WHEN n=$3-1 THEN 'Aurora (2020)'
      WHEN n<=$3 THEN (CASE WHEN n%10=0 THEN 'Star ' ELSE 'Movie ' END)||n||' (2025)'
      ELSE 'Series '||ref||' (2024) S01E'||ep||' Part' END,
    CASE WHEN n<=$3 THEN 'vod' ELSE 'episode' END,'Group '||(n%100),
    CASE WHEN n>$3 THEN 'tmdb:'||(1000000+ref)||':1:'||ep
      WHEN n%5=0 OR n>=$3-1 THEN '' ELSE 'tmdb:'||n END
   FROM (SELECT n,1+(n-$3-1)/50 AS ref,1+(n-$3-1)%50 AS ep FROM generate_series(1,$4::int) n) x
   RETURNING id,title,kind,category,provider)
   INSERT INTO playlist_items(playlist,media,title,kind,category,provider,series,season,episode,uses_media_text)
    SELECT $1,id,title,kind,category,provider,
      CASE WHEN kind='episode' THEN encode(sha256(convert_to('1|xtream/'||$1||'/'||(split_part(provider,':',2)::int-1000000),'UTF8')),'hex') END,
      CASE WHEN kind='episode' THEN 1 END,CASE WHEN kind='episode' THEN split_part(provider,':',4)::int END, (SELECT canonical_search FROM playlists WHERE id=$1)
    FROM saved`,
    [list, media, movies, movies + shows],
  );
  await q(
    `INSERT INTO playlist_shows(playlist,ref,title,code,category,provider,series,modified,source_revision)
    SELECT $1::int,n::text,'Series '||n||' (2024)','1','Series','tmdb:'||(1000000+n),
     encode(sha256(convert_to('1|xtream/'||$1||'/'||n,'UTF8')),'hex'),'1700000000',1
    FROM generate_series(1,$2::int) n`,
    [list, shows],
  );
  await q(
    "INSERT INTO lineup SELECT playlist,media,kind,'n:'||category,category FROM playlist_items WHERE playlist=$1",
    [list],
  );
}

async function call(
  path: string,
  payload?: object,
  method = payload ? "POST" : "GET",
  status = 200,
) {
  const result = await app.inject({ url: `/api/${path}`, method, headers, payload });
  assert.equal(result.statusCode, status, `${path} ${result.statusCode}`);
  return result.body ? result.json() : null;
}
const match = (payload: object) => call("library/matches", payload);
const movie = { kind: "vod", title: "It", year: 2017, providers: ["tt1396484", "tmdb:15396124"] };
const episode = {
  kind: "episode",
  title: "Series 1",
  year: 2024,
  season: 1,
  episode: 3,
  providers: ["tmdb:1000001:1:3"],
};
async function cached(playlist: number) {
  const shows = await match({
    kind: "series",
    title: "Series 1",
    providers: ["tmdb:1000001"],
    playlist,
  });
  assert.equal(shows.items.length, 1);
  assert.equal(shows.items[0].ref, "1");
  assert.equal((await call(`playlists/${playlist}/shows/1/episodes`, {})).episodes, 50);
  const results = await match({ ...episode, playlist });
  assert.equal(results.items.length, 1);
  assert.equal(results.items[0].episode, 3);
  return results.items[0].id;
}

async function append() {
  const upload = token();
  await q("INSERT INTO playlist_uploads(token,owner) VALUES($1,1)", [upload]);
  await q(
    `INSERT INTO playlist_stage(upload,fingerprint,address,metadata)
     SELECT $1,$1||n,$2,jsonb_build_object('kind','episode','title','Additional (2021) S01E'||n,
       'group','Extra','providerId','','series',$1::text,'season',1,'episode',n)
     FROM generate_series(1,10) n`,
    [upload, media],
  );
  await call("playlists/1", { revision: 1, append: true, upload }, "PUT");
}

// Republish the same synthetic membership while viewers search. Use the
// normal authorized upload endpoint, without fetching any provider URLs.
async function refresh() {
  const upload = token();
  await q("INSERT INTO playlist_uploads(token,owner) VALUES($1,1)", [upload]);
  await q(
    `INSERT INTO playlist_stage(upload,fingerprint,address,metadata)
    SELECT $1,m.fingerprint,m.address,jsonb_strip_nulls(jsonb_build_object('title',i.title,'group',i.category,
      'providerId',i.provider,'kind',i.kind,'series',i.series,'season',i.season,'episode',i.episode))
    FROM playlist_items i JOIN media m ON m.id=i.media WHERE i.playlist=1`,
    [upload],
  );
  await q(
    `INSERT INTO playlist_stage(upload,fingerprint,address,metadata)
    SELECT $1,'show/'||ref,'unused',jsonb_build_object('title',title,'group',category,
      'providerId',provider,'kind','episode','showRef',ref,'categoryId','1') FROM playlist_shows WHERE playlist=1`,
    [upload],
  );
  await q("ANALYZE playlist_stage");
  const before = performance.now();
  let elapsed = 0;
  const put = call("playlists/1", { revision: 1, upload }, "PUT").finally(() => {
    elapsed = performance.now() - before;
  });
  const viewers = process.argv.includes("--viewers") ? 16 : 4;
  await Promise.all([
    put,
    measure(
      viewers === 4 ? "movie during publication" : "movie and episode during publication",
      async (i) => {
        // A personal playlist already contains its episodes. Only a managed
        // connection can call the provider expansion endpoint.
        if (viewers === 16 && i % 2 === 1)
          assert.equal((await match({ ...episode, playlist: 1 })).items.length, 1);
        else assert.equal((await match(movie)).items.length, lists);
      },
      viewers,
      2400,
      150,
      () => elapsed > 0,
    ),
  ]);
  console.log(JSON.stringify({ publicationMs: ms(elapsed) }));
}

async function plan(name: string, args: unknown[]) {
  const query = readFileSync(new URL(`../server/src/sql/${name}.sql`, import.meta.url), "utf8");
  type Node = {
    Plans?: Node[];
    "Index Name"?: string;
    "Shared Hit Blocks": number;
    "Shared Read Blocks": number;
    "Temp Written Blocks": number;
  };
  const [data] = await q<{ "QUERY PLAN": { Plan: Node }[] }>(
    `EXPLAIN (ANALYZE,BUFFERS,TIMING OFF,FORMAT JSON) ${query}`,
    args,
  );
  const tree = data?.["QUERY PLAN"][0]?.Plan;
  assert.ok(tree);
  function indexes(node: Node): string[] {
    return [node["Index Name"] ?? "", ...(node.Plans ?? []).flatMap(indexes)].filter(Boolean);
  }
  const used = indexes(tree);
  console.log(
    JSON.stringify({
      name,
      indexes: used,
      buffers: tree["Shared Hit Blocks"] + tree["Shared Read Blocks"],
      temp: tree["Temp Written Blocks"],
    }),
  );
  assert.ok(used.includes(name === "matches" ? "catalog_matches" : "catalog_shows"));
  assert.equal(tree["Temp Written Blocks"], 0, "Exact lookups should not spill to disk");
}

// These requests run sequentially on the private fixture. Report the delta
// for each term so a single slow plan cannot hide among the other searches.
async function pageStats() {
  const [row] = await q<{ calls: number; buffers: number; temp: number }>(
    `SELECT coalesce(sum(calls),0)::int AS calls,
      coalesce(sum(shared_blks_hit+shared_blks_read),0)::int AS buffers,
      coalesce(sum(temp_blks_written),0)::int AS temp
     FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())
       AND query LIKE '%/* library.page */%' AND query NOT LIKE 'EXPLAIN%'`,
  );
  assert.ok(row);
  return row;
}

try {
  await q("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
  console.log(
    JSON.stringify({
      total,
      lists,
      pg: await q(
        "SELECT current_setting('server_version') AS version,current_setting('work_mem') AS work_mem,to_regclass('picker_titles') AS trgm",
      ),
    }),
  );
  for (let i = 1; i <= lists; i++) {
    await seed(i, Math.floor(total / lists) + (i <= total % lists ? 1 : 0));
    console.log("Seeded playlist", i);
  }
  for (const table of ["media", "playlist_items", "lineup", "playlist_shows", "playlists"])
    await q(`VACUUM ANALYZE ${table}`);
  const matches = await match(movie);
  assert.equal(matches.items.length, lists);
  for (const item of matches.items) assert.equal(item.mode, "api");
  assert.deepEqual((await match({ ...movie, year: 1990 })).items, []);
  const firstEpisode = await cached(1);
  for (const id of [matches.items[0].id, firstEpisode]) {
    const play = await call(`media/${id}/playback`, {}, "POST", 201);
    assert.equal(play.url, address);
    await call(`playback/${play.playbackId}`, undefined, "DELETE", 204);
  }
  await plan("matches", [1, 0, "vod", movie.providers, 2017, "It", "", null, [], []]);
  await plan("matches", [1, 0, "episode", episode.providers, 2024, "Series 1", ":1:3", 1, [], []]);
  await plan("matching-shows", [1, 1, "", ["tmdb:1000001"], "Series 1"]);
  for (const parallel of [1, 4, 8, 16]) {
    const count = parallel === 1 ? samples : parallel * 6;
    await measure(
      "short movie",
      async () => assert.equal((await match(movie)).items.length, lists),
      parallel,
      count,
    );
    await measure("cached episode", (i) => cached(1 + (i % lists)), parallel, count);
    if (lists > 1) {
      // Android checks up to three Xtream assignments in parallel. Each needs
      // its own show reference, expansion status and scoped episode matches.
      await measure(
        "episode across all playlists",
        async () => {
          const ids = await Promise.all(Array.from({ length: lists }, (_, i) => cached(i + 1)));
          assert.equal(new Set(ids).size, lists);
        },
        parallel,
        count,
      );
    }
    await measure(
      "different movies",
      async (i) => {
        const n = 10 * (i + 1);
        assert.equal(
          (await match({ kind: "vod", title: `Star ${n}`, year: 2025 })).items.length,
          lists,
        );
      },
      parallel,
      count,
    );
  }
  for (const filter of ["kind=vod&", ""]) {
    for (const term of ["Aurora", "Star", "Movie", "Missing"]) {
      const label = (filter ? "playlist " : "all kinds in playlist ") + term;
      const before = await pageStats();
      await measure(label, async (i) => {
        const page = await call(`library?${filter}playlist=${1 + (i % lists)}&q=${term}`);
        assert.equal(page.items.length, term === "Aurora" ? 1 : term === "Missing" ? 0 : 50);
      });
      const after = await pageStats();
      assert.equal(after.calls - before.calls, samples);
      const meanBuffers = ms((after.buffers - before.buffers) / samples);
      const temp = after.temp - before.temp;
      console.log(JSON.stringify({ search: label, meanBuffers, temp }));
      if (process.argv.includes("--mixed-search")) {
        assert.ok(meanBuffers < 10000, `Scoped search scanned unrelated media for ${term}`);
        assert.equal(temp, 0);
      }
    }
  }
  if (process.argv.includes("--mixed-search")) {
    for (const term of ["Movie", "Star"]) {
      const last = (
        await q<{ id: number }>(
          "SELECT media AS id FROM playlist_items WHERE playlist=1 AND kind='vod' ORDER BY media DESC OFFSET 2048 LIMIT 1",
        )
      )[0];
      assert.ok(last);
      const before = await pageStats();
      await measure("deep playlist " + term, async () => {
        const page = await call(`library?kind=vod&playlist=1&q=${term}&after=${last.id}`);
        assert.equal(page.items.length, 50);
        assert.ok(
          page.items.every(
            (row: { id: number }, n: number) => row.id > (n === 0 ? last.id : page.items[n - 1].id),
          ),
        );
      });
      const after = await pageStats();
      assert.equal(after.calls - before.calls, samples);
      assert.equal(after.temp, before.temp);
      assert.ok((after.buffers - before.buffers) / samples < 10000);
    }
  }
  await measure("playlist totals", async () =>
    assert.equal((await call("playlists")).length, lists),
  );
  // The general append endpoint has the same publication and reconciliation
  // path as a provider expansion. It only accepts a personal playlist.
  await q("UPDATE playlists SET connection=NULL WHERE id=1");
  const entries = (await call("playlists")).find((p: { id: number }) => p.id === 1).entries;
  await measure("stage and append 10", append);
  assert.equal(
    (await call("playlists")).find((p: { id: number }) => p.id === 1).entries,
    entries + 10 * samples,
  );
  if (process.argv.includes("--refresh")) await refresh();
  const reads =
    await q(`SELECT substring(query from '/\\* ([a-z.]+) \\*/') AS label,sum(calls)::int AS calls,
   round(sum(total_exec_time)::numeric,1) AS ms,sum(shared_blks_hit+shared_blks_read)::bigint AS buffers,
   sum(temp_blks_written)::bigint AS temp
   FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())
     AND query ~ '/\\* (catalog|playlist|library)\\.' AND query NOT LIKE 'EXPLAIN%'
   GROUP BY 1 ORDER BY 1`);
  console.log(JSON.stringify({ statements: reads }));
} finally {
  await app.close();
}
