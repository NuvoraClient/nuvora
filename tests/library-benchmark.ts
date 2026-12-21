import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { ingest } from "../server/library.ts";
import { digest, token, vault } from "../server/security.ts";

const dir = await mkdtemp(join(tmpdir(), "nuvora-bench-"));
const db = await connect(join(dir, "database"), process.env.NUVORA_TEST_DATABASE_URL);
const key = token();
const app = await createApp(db, { key });
const session = token();
const count = 100000;
async function* channels() {
  for (let n = 0; n < count; n += 100) {
    let text = "";
    for (let i = n; i < n + 100; i++) {
      text += `#EXTINF:-1 tvg-id="${i}" group-title="Demo",Channel ${i}\nhttps://media.invalid/live/${i}\n`;
    }
    yield Buffer.from(text);
  }
}
try {
  await db.query(
    "INSERT INTO accounts(username,password,admin) VALUES('benchmark','unusable',true)",
  );
  await db.query("INSERT INTO profiles(id,name) VALUES(1,'Benchmark')");
  await db.query(
    "INSERT INTO profile_access(account,profile,settings,sources) VALUES(1,1,true,true)",
  );
  await db.query(
    "INSERT INTO sessions(account,profile,digest,expires,access_expires) VALUES(1,1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
    [digest(session)],
  );
  const start = performance.now();
  const stats = await ingest(db, 1, channels(), vault(key).seal);
  assert.equal(stats.processed, count);
  const elapsedMs = Math.round(performance.now() - start);
  const samples: number[] = [];
  for (let i = 0; i < 50; i++) {
    const number = (i * 65537) % count;
    const before = performance.now();
    const result = await app.inject({
      url: `/api/library?q=${number}`,
      headers: { cookie: `nuvora=${session}` },
    });
    samples.push(performance.now() - before);
    assert.equal(result.statusCode, 200);
    assert.equal(result.json().items[0].title, `Channel ${number}`);
  }
  samples.sort((a, b) => a - b);
  const headers = { cookie: `nuvora=${session}`, "x-nuvora": "1" };
  const slot = await app.inject({ method: "POST", url: `/api/media/${count}/playback`, headers });
  assert.equal(slot.statusCode, 201);
  const playback = `/api/playback/${slot.json().playbackId}`;
  const reportStart = performance.now();
  const report = await app.inject({ method: "POST", url: `${playback}/started`, headers });
  const reportMs = performance.now() - reportStart;
  assert.equal(report.statusCode, 204);
  assert.equal((await app.inject({ method: "DELETE", url: playback, headers })).statusCode, 204);
  const historyStart = performance.now();
  const history = await app.inject({ url: "/api/library?kind=liveHistory", headers });
  const historyMs = performance.now() - historyStart;
  assert.equal(history.statusCode, 200);
  assert.equal(history.json().items.length, 1);
  assert.equal(history.json().items[0].id, count);
  const homeStart = performance.now();
  const home = await app.inject({ url: "/api/home", headers: { cookie: `nuvora=${session}` } });
  const homeMs = performance.now() - homeStart;
  assert.equal(home.statusCode, 200);
  assert.equal(home.json().liveHistory[0].id, count);
  assert.equal(home.json().recent.length, 10);
  assert.equal(home.json().recent[0].title, `Channel ${count - 1}`);
  assert.deepEqual(home.json().continueWatching, []);
  const overviewStart = performance.now();
  const response = await app.inject({
    url: "/api/overview",
    headers: { cookie: `nuvora=${session}` },
  });
  const overviewMs = Math.round(performance.now() - overviewStart);
  assert.equal(response.statusCode, 200);
  assert.deepEqual(response.json().library, { live: count, vod: 0, episode: 0, radio: 0 });
  console.log({
    reportMs,
    historyMs,
    homeMs,
    overviewMs,
    count,
    elapsedMs,
    searchP95Ms: samples[47],
    peakRssKiB: process.resourceUsage().maxRSS,
  });
} finally {
  await app.close();
  await rm(dir, { recursive: true, force: true });
}
