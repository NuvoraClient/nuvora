// Linux-only paired measurements. Run inside infrastructure/rust-postgres.sh.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { readFile } from "node:fs/promises";
import { createInterface } from "node:readline";
import { setTimeout as delay } from "node:timers/promises";
import pg from "pg";
import { token } from "../server/security.ts";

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
const password = token(),
  code = token();
const quantile = (values: number[], q: number) =>
  values.toSorted((a, b) => a - b)[Math.ceil(q * values.length) - 1] as number;
async function* entries() {
  for (let n = 0; n < count; n += 100) {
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
async function run(runtime: Runtime, round: number) {
  const name = `nuvora_bench_${round}_${runtime}`;
  await db.query(`CREATE DATABASE ${name}`);
  const target = new URL(url as string);
  target.pathname = `/${name}`;
  const executable =
    runtime === "node"
      ? [process.execPath, "dist/server/main.js"]
      : ["target/release/nuvora-server"];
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
  const timer = setTimeout(() => child.kill("SIGKILL"), 30 * 60 * 1000);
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
    const stream = await fetch(`${base}/api/playlist`, {
      method: "POST",
      headers: { ...headers, "content-type": "text/plain" },
      body: entries(),
      duplex: "half",
    } as unknown as RequestInit);
    assert.equal(stream.status, 200);
    assert.deepEqual(await stream.json(), { processed: count, skipped: 0 });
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
    const stats = {
      idleKiB: quantile(idle, 0.5),
      peakKiB,
      importMs,
      cpuMs,
      searchP95Ms: Number(quantile(samples, 0.95).toFixed(2)),
    };
    assert.ok(Object.values(stats).every((v) => Number.isFinite(v) && v > 0));
    console.log(JSON.stringify({ runtime, round, count, ...stats }));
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
  for (let round = 0; round <= repetitions; round++) {
    const order: Runtime[] = round % 2 ? ["rust", "node"] : ["node", "rust"];
    for (const runtime of order) {
      const stats = await run(runtime, round);
      if (round) results[runtime].push(stats);
    }
  }
  const median = (runtime: Runtime, key: keyof Sample) =>
    quantile(
      results[runtime].map((row) => row[key]),
      0.5,
    );
  const report = Object.fromEntries(
    (Object.keys(results.node[0] as Sample) as (keyof Sample)[]).map((key) => {
      const node = median("node", key),
        rust = median("rust", key);
      return [key, { node, rust, deltaPercent: Number(((rust / node - 1) * 100).toFixed(2)) }];
    }),
  );
  console.log(JSON.stringify({ count, repetitions, medians: report }));
} finally {
  await db.end();
}
