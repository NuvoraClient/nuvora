import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { stat } from "node:fs/promises";
import { join } from "node:path";
import { benchmarkServer } from "./benchmark-server.ts";
import { token } from "./fixture-crypto.ts";

const mode = process.argv[2] ?? "restore";
const count = Number(process.argv[3] ?? 100000);
assert.ok(["sync", "restore", "export"].includes(mode) && Number.isSafeInteger(count) && count > 0);
const home = process.env.NUVORA_HOME;
assert.ok(home);
const { app, db, headers, peakKiB } = await benchmarkServer();
try {
  let bytes = 0;
  let start = performance.now();
  if (mode === "sync") {
    const { epoch } = (await app.inject({ url: "/api/sync/snapshot", headers })).json();
    const writer = randomUUID();
    for (let i = 0; i < count; i += 50) {
      const edits = Array.from({ length: Math.min(count - i, 50) }, () => ({
        id: randomUUID(),
        base: 0,
        name: "audio",
        value: "en",
      }));
      const response = await app.inject({
        method: "POST",
        url: "/api/sync/push",
        headers,
        payload: { epoch, edits, writer, sequence: i / 50 + 1 },
      });
      assert.equal(response.statusCode, 200, response.body);
      assert.ok(response.json().results.every((r: { status: string }) => r.status === "ok"));
    }
    assert.deepEqual(await db.query("SELECT sequence FROM sync_writers"), [
      { sequence: Math.ceil(count / 50) },
    ]);
    assert.deepEqual(await db.query("SELECT 1 FROM sync_receipts LIMIT 1"), []);
    assert.deepEqual(await db.query("SELECT cursor FROM sync_state"), [{ cursor: count }]);
  } else {
    await db.query(
      `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,seconds)
      SELECT 1,md5(n::text),'private','Café 🎬 '||n,'vod','Movies','',n FROM generate_series(1,$1::int) AS n`,
      [count],
    );
    const password = token();
    const sections = ["activity"];
    const request = async (path: string, payload: object) => {
      const res = await app.inject({
        method: "POST",
        url: "/api/backups" + path,
        headers,
        payload,
      });
      assert.equal(res.statusCode, 200, res.body.slice(0, 160));
      return res.json();
    };
    start = performance.now();
    const { name } = await request("", { sections, secrets: false, password });
    bytes = (await stat(join(home, "backups", name))).size;
    assert.ok(bytes > 0);
    if (mode === "restore") {
      await db.query("UPDATE media SET seconds=0");
      const { review } = await request("/preview", { name, password });
      start = performance.now();
      const result = await request("/restore", { name, password, sections, review, replace: true });
      assert.ok(result.recovery.startsWith("recovery-"));
      assert.deepEqual(
        await db.query("SELECT count(*)::int AS n FROM media WHERE seconds=id AND revision=1"),
        [{ n: count }],
      );
    }
  }
  console.log({
    mode,
    count,
    bytes,
    ms: Math.round(performance.now() - start),
    peakKiB: await peakKiB(),
  });
} finally {
  await app.close();
}
