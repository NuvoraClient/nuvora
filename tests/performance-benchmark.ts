import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import {
  archiveKey,
  decodeArchive,
  encryptedArchive,
  restore,
  stageArchive,
} from "../server/archive.ts";
import { ArchiveStage } from "../server/archive-stage.ts";
import { digest, token } from "../server/security.ts";

// Use a separate, freshly created database for each run. Refuse populated databases.
const mode = process.argv[2] ?? "restore";
const count = Number(process.argv[3] ?? 100000);
assert.ok(
  ["restore", "buffered", "export", "sync"].includes(mode) &&
    Number.isSafeInteger(count) &&
    count > 0,
);
const url = process.env.NUVORA_TEST_DATABASE_URL;
assert.ok(
  url && new URL(url).pathname.startsWith("/nuvora_bench_"),
  "Use a disposable nuvora_bench_ database",
);
const db = await connect(undefined, url);
const dir = await mkdtemp(join(tmpdir(), "nuvora-performance-"));
const path = join(dir, "test.nuvora");
const key = token();
const session = token();
const app = await createApp(db, { key, home: dir });
try {
  assert.deepEqual(await db.query("SELECT 1 FROM accounts LIMIT 1"), []);
  await db.query(
    "INSERT INTO accounts(id,username,password,admin) VALUES(1,'benchmark','unused',true)",
  );
  await db.query("INSERT INTO profiles(id,name) VALUES(1,'Benchmark')");
  await db.query(
    "INSERT INTO profile_access(account,profile,settings,sources) VALUES(1,1,true,true)",
  );
  await db.query(
    "INSERT INTO sessions(account,profile,digest,expires,access_expires) VALUES(1,1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
    [digest(session)],
  );
  let bytes = 0;
  let start = performance.now();
  if (mode === "sync") {
    const headers = { cookie: "nuvora=" + session, "x-nuvora": "1" };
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
    const material = await archiveKey(password);
    start = performance.now();
    await db.transaction((q) =>
      writeFile(
        path,
        encryptedArchive(q, { sections: ["activity"], secrets: false }, key, material),
        { mode: 0o600 },
      ),
    );
    bytes = (await stat(path)).size;
    if (mode !== "export") {
      await db.query("UPDATE media SET seconds=0");
      start = performance.now();
      const stage = mode === "restore" ? new ArchiveStage() : undefined;
      try {
        const archive = stage
          ? (await stageArchive(stage, { path }, password)).data
          : await decodeArchive(await readFile(path, "utf8"), password);
        await db.transaction((q) => restore(q, archive, ["activity"], true, key, stage));
      } finally {
        stage?.close();
      }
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
    peakKiB: process.resourceUsage().maxRSS,
  });
} finally {
  await app.close();
  await rm(dir, { recursive: true, force: true });
}
