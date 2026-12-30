// Linux-only paired measurements. Run inside infrastructure/rust-postgres.sh.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { setTimeout as delay } from "node:timers/promises";
import pg from "pg";
import { token } from "./fixture-crypto.ts";
import { performanceFailures } from "./rust-performance.ts";
import { workloads } from "./rust-workloads.ts";

const url = process.env.NUVORA_TEST_DATABASE_URL;
assert.ok(
  url &&
    url === process.env.NUVORA_DATABASE_URL &&
    new URL(url).pathname === "/nuvora_test" &&
    new URL(url).hostname === "127.0.0.1",
  "Run the disposable PostgreSQL harness",
);
const db = new pg.Client({ connectionString: url });
const count = Number(process.argv[2] ?? 100000);
const repetitions = Number(process.argv[3] ?? 5);
assert.ok(
  [10000, 100000, 2600000].includes(count) &&
    Number.isInteger(repetitions) &&
    repetitions >= 1 &&
    repetitions <= 5,
);
const suite = process.argv.includes("--suite");
const gate = process.argv.includes("--gate");
const single = process.argv.includes("--rust-only");
const soak = Number(process.env.NUVORA_SOAK_SECONDS ?? 0);
assert.ok(Number.isSafeInteger(soak) && soak >= 0 && soak <= 28800);
if (suite || soak) assert.ok(count <= 100000);
if (gate)
  assert.ok(
    !soak && !single && repetitions === 5 && count >= 100000,
    "A paired gate requires five repetitions and full-size data",
  );
if (single) assert.ok(repetitions === 1 && !soak);
if (soak) assert.ok(!suite);
const home = process.env.NUVORA_HOME;
assert.ok(home);
const password = token(),
  code = token();
const quantile = (values: number[], q: number) =>
  values.toSorted((a, b) => a - b)[Math.ceil(q * values.length) - 1] as number;
const batch = process.argv.includes("--batch") ? Math.min(count, 100000) : count;
async function* entries(offset: number) {
  for (let n = offset; n < offset + batch; n += 100) {
    let text = "";
    for (let i = n; i < n + 100; i++) {
      const kind = i < 100000 ? "live" : i < 600000 ? "movie" : "series";
      const sequence =
        kind === "series"
          ? ` series-id="s${Math.floor((i - 600000) / 20)}" season="1" episode="${1 + (i % 20)}"`
          : "";
      text += `#EXTINF:-1 tvg-id="${i}" group-title="Demo"${sequence},Channel ${i}\nhttps://media.invalid/${kind}/${i}\n`;
    }
    yield Buffer.from(text);
  }
}
type Runtime = "node" | "rust";
// One shared prefix, with most episodes after 600,000 unrelated rows.
// Keep these diagnostics outside timed imports and the paired beta 4 gate.
async function mixedSearch(base: string, headers: Record<string, string>) {
  const playlists = await fetch(base + "/api/playlists", { headers });
  assert.equal(playlists.status, 200);
  const [list] = await playlists.json();
  assert.ok(list.quick && list.id > 0);
  for (const scope of ["", "&playlist=" + list.id]) {
    for (const [kind, unique] of [
      ["episode", "1644822"],
      ["vod", "511111"],
      ["live", "54678"],
    ] as const) {
      for (const term of [unique, "absent", "Channel"]) {
        const times: number[] = [];
        const url = `${base}/api/library?kind=${kind}&q=${term}${scope}`;
        for (let i = 0; i < 25; i++) {
          const start = performance.now();
          const response = await fetch(url, { headers });
          assert.equal(response.status, 200);
          const page = await response.json();
          if (i) times.push(performance.now() - start);
          assert.equal(page.items.length, term === "Channel" ? 50 : term === unique ? 1 : 0);
          if (term === unique) assert.equal(page.items[0].title, "Channel " + term);
          for (const item of page.items) assert.equal(item.kind, kind);
        }
        console.log(
          JSON.stringify({
            scoped: !!scope,
            kind,
            term,
            p95Ms: Number(quantile(times, 0.95).toFixed(2)),
          }),
        );
      }
    }
  }
}

async function run(runtime: Runtime, round: number) {
  const name = `nuvora_bench_${round}_${runtime}`;
  await db.query(`CREATE DATABASE ${name}`);
  const target = new URL(url as string);
  target.pathname = `/${name}`;
  const executable =
    runtime === "node"
      ? [process.execPath, "dist/beta4/dist/server/main.js"]
      : [process.env.NUVORA_RUST_BINARY ?? "target/release/nuvora-server"];
  const child = spawn(
    "systemd-run",
    [
      "--user",
      "--scope",
      "--quiet",
      "--property=MemoryMax=1G",
      "--property=CPUQuota=200%",
      ...executable,
    ],
    {
      env: {
        ...process.env,
        NUVORA_DATABASE_URL: target.href,
        NUVORA_HOME: join(home as string, name),
        NUVORA_PORT: "0",
        NUVORA_SETUP_CODE: code,
        NUVORA_SLOW_QUERY_MS: "0",
        NODE_ENV: "production",
      },
      stdio: ["ignore", "pipe", "inherit"],
    },
  );
  const exit = once(child, "exit");
  const lines = createInterface({ input: child.stdout });
  const timer = setTimeout(() => child.kill("SIGKILL"), (soak + 30 * 60) * 1000);
  try {
    let base = "";
    for await (const line of lines) {
      const row = JSON.parse(line);
      if (row.service === "nuvora-server") {
        base = row.address;
        break;
      }
    }
    assert.ok(base && child.pid, "Server failed to launch");
    child.stdout.resume();
    const proc = `/proc/${child.pid}`;
    const group = (await readFile(`${proc}/cgroup`, "utf8")).match(/^0::(.+)$/m)?.[1];
    assert.ok(group?.endsWith(".scope"));
    const control = async (file: string) =>
      (await readFile(`/sys/fs/cgroup${group}/${file}`, "utf8")).trim();
    assert.equal(await control("cpu.max"), "200000 100000");
    assert.equal(await control("memory.max"), "1073741824");
    const cpu = async () =>
      Number((await control("cpu.stat")).match(/usage_usec (\d+)/)?.[1]) / 1000;
    const memory = async (field: string) =>
      Number(
        (await readFile(`${proc}/status`, "utf8")).match(new RegExp(`${field}:\\s+(\\d+)`))?.[1],
      );
    const credentials = { username: "benchmark", password };
    const sign = async (path: string, payload: object) =>
      fetch(base + path, {
        method: "POST",
        headers: { "x-nuvora": "1", "content-type": "application/json" },
        body: JSON.stringify(payload),
      });
    const setup = await sign("/api/setup", { ...credentials, code });
    assert.equal(setup.status, 201);
    await setup.arrayBuffer();
    const session = await sign("/api/login", credentials);
    assert.equal(session.status, 200);
    await session.arrayBuffer();
    const cookie = session.headers
      .getSetCookie()
      .map((s) => s.split(";")[0])
      .join("; ");
    const headers = { cookie, "x-nuvora": "1" };
    await delay(1000);
    const idle: number[] = [];
    for (let i = 0; i < 5; i++) {
      idle.push(await memory("VmRSS"));
      await delay(200);
    }
    const cpuStart = await cpu();
    const before = performance.now();
    for (let offset = 0; offset < count; offset += batch) {
      const stream = await fetch(`${base}/api/playlist`, {
        method: "POST",
        headers: { ...headers, "content-type": "text/plain" },
        body: entries(offset),
        duplex: "half",
      } as unknown as RequestInit);
      assert.equal(stream.status, 200);
      assert.deepEqual(await stream.json(), { processed: batch, skipped: 0 });
    }
    const importMs = Math.round(performance.now() - before);
    const cpuMs = Math.round((await cpu()) - cpuStart);
    const peakKiB = await memory("VmHWM");
    const samples: number[] = [];
    for (let i = 0; i < 55; i++) {
      const key = (i * 65537) % count;
      const start = performance.now();
      const response = await fetch(`${base}/api/library?q=${key}`, { headers });
      assert.equal(response.status, 200);
      assert.equal((await response.json()).items[0].title, `Channel ${key}`);
      if (i >= 5) samples.push(performance.now() - start);
    }
    // Repeat a high-frequency term long enough to catch a switch to a generic
    // PostgreSQL plan. Alternate the first page with a cursor near the end.
    const broadSamples: number[] = [];
    for (let i = 0; i < 55; i++) {
      const after = i % 2 === 0 ? 0 : count - 60;
      const start = performance.now();
      const response = await fetch(`${base}/api/library?q=Channel&after=${after}`, { headers });
      assert.equal(response.status, 200);
      const page = await response.json();
      if (i >= 5) broadSamples.push(performance.now() - start);
      assert.equal(page.items.length, 50);
      assert.equal(page.items[0].id, after + 1);
      assert.equal(page.next, after + 50);
    }
    const missing = await fetch(base + "/api/library?q=absent", { headers });
    assert.equal(missing.status, 200);
    assert.deepEqual(await missing.json(), { items: [], next: null });
    if (count === 2600000) {
      const check = new pg.Client({ connectionString: target.href });
      await check.connect();
      try {
        const counts = await check.query(
          "SELECT kind,count(*)::int AS n FROM media GROUP BY kind ORDER BY kind",
        );
        assert.deepEqual(counts.rows, [
          { kind: "episode", n: 2000000 },
          { kind: "live", n: 100000 },
          { kind: "vod", n: 500000 },
        ]);
        assert.equal(
          (
            await check.query(
              "SELECT count(DISTINCT series)::int AS n FROM playlist_items WHERE series IS NOT NULL",
            )
          ).rows[0].n,
          100000,
        );
      } finally {
        await check.end();
      }
    }

    let extra: Record<string, number> = {};
    if (suite || soak) {
      const fixture = new pg.Client({ connectionString: target.href });
      await fixture.connect();
      try {
        extra = await workloads(base, fixture, cookie, count, { cpu, memory }, soak);
      } finally {
        await fixture.end();
      }
    }
    const storage = await db.query("SELECT pg_database_size($1::name)::float8 AS bytes", [name]);
    const stats = {
      ...extra,
      databaseBytes: storage.rows[0].bytes,
      idleKiB: quantile(idle, 0.5),
      peakKiB,
      importMs,
      cpuMs,
      searchP95Ms: Number(quantile(samples, 0.95).toFixed(2)),
      broadSearchP95Ms: Number(quantile(broadSamples, 0.95).toFixed(2)),
    };
    assert.ok(Object.values(stats).every((v) => Number.isFinite(v) && v > 0));
    console.log(JSON.stringify({ runtime, round, count, ...stats }));
    if (single && count === 2600000 && batch < count) await mixedSearch(base, headers);
    return stats;
  } finally {
    clearTimeout(timer);
    lines.close();
    child.kill("SIGTERM");
    const force = setTimeout(() => child.kill("SIGKILL"), 10000);
    try {
      assert.equal((await exit)[0], 0);
    } finally {
      clearTimeout(force);
    }
    // Only databases created by this run on the disposable local instance.
    await db.query(`DROP DATABASE ${name}`);
  }
}
type Sample = Awaited<ReturnType<typeof run>>;
const results: Record<Runtime, Sample[]> = { node: [], rust: [] };
await db.connect();
try {
  assert.equal(
    (await db.query("SELECT 1 FROM pg_tables WHERE schemaname='public' LIMIT 1")).rowCount,
    0,
  );
  if (soak || single) {
    await run("rust", 0);
  } else {
    for (let round = 0; round <= repetitions; round++) {
      const order: Runtime[] = round % 2 ? ["rust", "node"] : ["node", "rust"];
      for (const runtime of order) {
        const stats = await run(runtime, round);
        if (round) results[runtime].push(stats);
      }
    }
    const report = Object.fromEntries(
      (Object.keys(results.node[0] as Sample) as (keyof Sample)[]).map((key) => {
        const nodeSamples = results.node.map((row) => row[key]);
        const rustSamples = results.rust.map((row) => row[key]);
        const node = quantile(nodeSamples, 0.5);
        const rust = quantile(rustSamples, 0.5);
        const deltaPercent = Number(((rust / node - 1) * 100).toFixed(2));
        return [key, { node, rust, deltaPercent, nodeSamples, rustSamples }];
      }),
    );
    const failures = performanceFailures(report);
    console.log(JSON.stringify({ count, batch, repetitions, suite, medians: report, failures }));
    if (gate) assert.deepEqual(failures, []);
  }
} finally {
  await db.end();
}
