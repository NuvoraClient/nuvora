import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { setTimeout as delay } from "node:timers/promises";
import type pg from "pg";
import { digest, token } from "../server/security.ts";

type Metrics = Record<string, number>;
type Probe = { cpu: () => Promise<number>; memory: (field: string) => Promise<number> };
const p95 = (values: number[]) =>
  Number(values.toSorted((a, b) => a - b)[Math.ceil(0.95 * values.length) - 1]?.toFixed(2));
async function* schedule(channels: number) {
  for (let i = 0; i < channels; i++) {
    let chunk = "";
    for (let n = 0; n < 504; n++) {
      const start = 1800000000 + n * 1800;
      chunk += `${JSON.stringify({ channel: String(i), start, stop: start + 1800, title: `Programme ${n}`, description: "Demo" })}\n`;
    }
    yield Buffer.from(chunk);
  }
  yield Buffer.from(`${JSON.stringify({ end: channels * 504 })}\n`);
}
export async function workloads(
  base: string,
  db: pg.Client,
  owner: string,
  count: number,
  probe: Probe,
  soak: number,
) {
  const stats: Metrics = {};
  const request = async (
    path: string,
    cookie = owner,
    payload?: unknown,
    method = payload === undefined ? "GET" : "POST",
    status = 200,
  ) => {
    const start = performance.now();
    const res = await fetch(`${base}/api/${path}`, {
      method,
      headers: {
        cookie,
        "x-nuvora": "1",
        ...(payload === undefined ? {} : { "content-type": "application/json" }),
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(240000),
    });
    assert.equal(res.status, status, `${method} ${path}`);
    const body = res.status === 204 ? null : await res.json();
    return { body, ms: performance.now() - start };
  };
  async function sample(label: string, fn: () => Promise<void>) {
    const cpu = await probe.cpu(),
      start = performance.now();
    await fn();
    stats[`${label}Ms`] = Math.round(performance.now() - start);
    stats[`${label}CpuMs`] = Math.round((await probe.cpu()) - cpu);
    stats[`${label}PeakKiB`] = await probe.memory("VmHWM");
  }
  const clients: string[] = [];
  for (let i = 0; i < 16; i++) {
    const access = token();
    await db.query(
      "INSERT INTO sessions(account,profile,expires,access_expires,device,digest) SELECT account,profile,now()+interval '10 hours',now()+interval '10 hours',$1,$2 FROM sessions ORDER BY id LIMIT 1",
      [`Synthetic viewer ${i}`, digest(access)],
    );
    clients.push(`nuvora=${access}`);
  }
  const media = (await db.query("SELECT id FROM media ORDER BY id LIMIT 16")).rows;
  const viewers = async (n: number, cycles: number, wait: number) => {
    const samples: number[] = [],
      beats: number[] = [];
    const slots = await Promise.all(
      clients.slice(0, n).map(async (c, i) => {
        const { body } = await request(`media/${media[i].id}/playback`, c, {}, "POST", 201);
        assert.ok(body.url.startsWith("https://media.invalid/live/"));
        const path = `playback/${body.playbackId}`;
        await request(`${path}/started`, c, {}, "POST", 204);
        return { path, c };
      }),
    );
    try {
      for (let tick = 0; tick < cycles; tick++) {
        await Promise.all(
          slots.map(async ({ path, c }, i) => {
            const key = (tick * 5011 + i * 7919) % count;
            const search = await request(`library?q=${key}`, c);
            assert.equal(search.body.items[0].title, `Channel ${key}`);
            const beat = await request(path, c, undefined, "PUT", 204);
            if (tick >= 2) {
              samples.push(search.ms);
              beats.push(beat.ms);
            }
          }),
        );
        if (wait) await delay(wait);
      }
    } finally {
      await Promise.all(slots.map(({ path, c }) => request(path, c, undefined, "DELETE", 204)));
    }
    return { search: p95(samples), heartbeat: p95(beats) };
  };
  if (soak) {
    const start = performance.now(),
      end = start + soak * 1000;
    let round = 0,
      reportAt = start;
    const rss: number[] = [];
    while (performance.now() < end) {
      const n = [1, 4, 8, 16][round % 4] ?? 1;
      const latency = await viewers(n, 5, Math.min(3000, soak * 5));
      assert.equal((await db.query("SELECT 1 FROM playbacks LIMIT 1")).rowCount, 0);
      rss.push(await probe.memory("VmRSS"));
      if (performance.now() >= reportAt) {
        console.log(
          JSON.stringify({
            elapsedSeconds: Math.round((performance.now() - start) / 1000),
            round,
            n,
            latency,
            rssKiB: rss.at(-1),
            peakKiB: await probe.memory("VmHWM"),
          }),
        );
        reportAt = performance.now() + 300000;
      }
      round++;
    }
    console.log(
      JSON.stringify({
        soakSeconds: soak,
        rounds: round,
        firstKiB: rss[0],
        lastKiB: rss.at(-1),
        maxKiB: Math.max(...rss),
      }),
    );
    return stats;
  }
  for (const n of [1, 4, 8, 16]) {
    await sample(`viewers${n}`, async () => {
      const result = await viewers(n, 22, 0);
      stats[`search${n}P95Ms`] = result.search;
      stats[`heartbeat${n}P95Ms`] = result.heartbeat;
    });
  }
  const list = (await db.query("SELECT id,revision FROM playlists WHERE quick")).rows[0];
  const channels = count === 100000 ? 4000 : 40;
  await sample("guide", async () => {
    const result = await fetch(`${base}/api/playlists/${list.id}/guide?revision=${list.revision}`, {
      method: "PUT",
      headers: { cookie: owner, "x-nuvora": "1", "content-type": "text/plain" },
      body: schedule(channels),
      duplex: "half",
    } as unknown as RequestInit);
    assert.equal(result.status, 200);
    assert.equal((await result.json()).processed, channels * 504);
  });
  const page = [];
  for (let i = 0; i < 55; i++) {
    const { body, ms } = await request(
      `guide?ordered=true&start=${1800000000 + 1800 * ((i * 29) % 496)}`,
    );
    assert.ok(body.items[0].guide.length >= 1);
    if (i >= 5) page.push(ms);
  }
  stats.guideP95Ms = p95(page);
  const password = token(),
    sections = ["activity"];
  await db.query("UPDATE media SET seconds=id");
  const backup = (await request("backups", owner, { password, sections, secrets: false })).body;
  const source = { name: backup.name, password };
  await sample("preview", async () => {
    const preview = (await request("backups/preview", owner, source)).body;
    assert.equal(preview.accounts[0].media, count);
    backup.review = preview.review;
  });
  await db.query("UPDATE media SET seconds=0");
  await sample("restore", async () => {
    const result = await request("backups/restore", owner, {
      ...source,
      review: backup.review,
      sections,
      replace: true,
    });
    assert.ok(result.body.recovery.startsWith("recovery-"));
  });
  assert.equal(
    (await db.query("SELECT count(*)::int AS n FROM media WHERE seconds=id")).rows[0].n,
    count,
  );
  const { epoch } = (await request("sync/snapshot")).body,
    writer = randomUUID();
  const pushes: number[] = [];
  await sample("sync", async () => {
    for (let i = 0; i < count; i += 50) {
      const edits = Array.from({ length: 50 }, () => ({
        id: randomUUID(),
        base: 0,
        name: "audio",
        value: "en",
      }));
      const { body, ms } = await request("sync/push", owner, {
        epoch,
        writer,
        sequence: i / 50 + 1,
        edits,
      });
      assert.equal(body.results.length, 50);
      pushes.push(ms);
    }
  });
  stats.syncP95Ms = p95(pushes);
  assert.equal((await db.query("SELECT cursor FROM sync_state")).rows[0].cursor, count);
  return stats;
}
