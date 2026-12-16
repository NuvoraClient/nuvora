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
const count = 4000;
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
  await db.query(
    "INSERT INTO sessions(account,digest,expires,access_expires) VALUES(1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
    [digest(session)],
  );
  const stats = await ingest(db, 1, channels(), vault(key).seal);
  assert.equal(stats.processed, count);
  const start = 1800000000;
  await db.query(`INSERT INTO programmes(playlist,channel,starts,ends,title,description)
    SELECT playlist,provider,${start}+1800*n,${start}+1800*(n+1),'Show '||n,'Demo'
    FROM playlist_items CROSS JOIN generate_series(0,503) AS n`);
  await db.query("ANALYZE programmes");
  const samples: number[] = [];
  let bytes = 0;
  for (let i = 0; i < 50; i++) {
    const after = (i * 127) % (count - 12);
    const before = performance.now();
    const result = await app.inject({
      url: `/api/guide?start=${start + 1800 * ((i * 73) % 499)}&after=${after}`,
      headers: { cookie: `nuvora=${session}` },
    });
    samples.push(performance.now() - before);
    assert.equal(result.statusCode, 200);
    const page = result.json();
    assert.equal(page.next, after + 12);
    assert.equal(page.items.length, 12);
    for (const channel of page.items) assert.equal(channel.guide.length, 6);
    bytes = Math.max(bytes, result.rawPayload.length);
  }
  samples.sort((a, b) => a - b);
  console.log({
    channels: count,
    programmes: count * 504,
    medianMs: samples[24],
    p95Ms: samples[47],
    maxBytes: bytes,
  });
} finally {
  await app.close();
  await rm(dir, { recursive: true, force: true });
}
