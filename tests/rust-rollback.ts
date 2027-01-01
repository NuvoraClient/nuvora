import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import pg from "pg";
import { transfer } from "../packages/database/transfer-pglite.ts";
import { token } from "./fixture-crypto.ts";
import { disposable, rustProcess, serverBinary } from "./rust-process.ts";

const embedded = process.argv.includes("--pglite");
const home = process.env.NUVORA_HOME;
const key = process.env.NUVORA_MEDIA_KEY;
assert.ok(home && key);
const db = new pg.Client({ connectionString: disposable() });
await db.connect();
assert.equal(
  (await db.query("select 1 from pg_tables where schemaname='public' limit 1")).rowCount,
  0,
);
await db.end();
if (embedded) await writeFile(join(home, "media.key"), key, { flag: "wx", mode: 0o600 });
const account = { username: "rollback", password: token() };
const setup = token(),
  password = token();
const sections = ["library", "settings", "lists", "activity", "providers"];
const config = { sections, password, secrets: true };
const source = "https://media.invalid/private/movie.mp4";
const endpoint = { url: "https://catalog.invalid/manifest.json", key: token() };
let cookie = "",
  service = 0,
  media = 0;
const archives: { name: string; review: string; version: 2 | 3 }[] = [];
for (const phase of ["beta4", "rust", "rollback", "reupgrade"]) {
  const oldServer = phase === "beta4" || phase === "rollback";
  if (embedded && phase === "rust") await transfer(home, disposable());
  if (phase === "rollback") execFileSync(serverBinary(), ["rollback-catalog"]);
  const server = await rustProcess(
    process.cwd(),
    {
      NUVORA_SETUP_CODE: setup,
      ...(embedded && phase === "beta4" ? { NUVORA_DATABASE_URL: "" } : {}),
    },
    oldServer,
  );
  async function call(
    path: string,
    payload?: unknown,
    method = payload === undefined ? "GET" : "POST",
    status = 200,
  ) {
    const res = await fetch(`${server.base}/api/${path}`, {
      method,
      headers: {
        cookie,
        "x-nuvora": "1",
        ...(payload === undefined
          ? {}
          : { "content-type": typeof payload === "string" ? "text/plain" : "application/json" }),
      },
      body: typeof payload === "string" ? payload : JSON.stringify(payload),
    });
    assert.equal(res.status, status, `${phase} ${path}`);
    if (path === "login")
      cookie = res.headers
        .getSetCookie()
        .map((s) => s.split(";")[0])
        .join("; ");
    return res.status === 204 ? null : res.json();
  }
  try {
    if (phase === "beta4") {
      await call("setup", { ...account, code: setup }, "POST", 201);
      await call("login", account);
      const owner = await call("me");
      await call("playlist", `#EXTM3U\n#EXTINF:123,Rollback fixture\n${source}`);
      media = (await call("library")).items[0].id;
      service = (
        await call("admin/connections", {
          kind: "addon",
          label: "Backup",
          profiles: [owner.profileId],
          hours: 0,
          endpoint,
        })
      ).id;
      await call("backups/schedule", { ...config, days: 1, keep: 1 }, "PUT");
    }
    const user = await call("me");
    assert.equal(user.username, account.username);
    assert.equal(user.admin, true);
    assert.deepEqual(
      await call(`admin/connections/${service}/reveal`, { password: account.password }),
      endpoint,
    );
    const slot = await call(`media/${media}/playback`, {}, "POST", 201);
    assert.equal(slot.url, source);
    await call(`playback/${slot.playbackId}`, undefined, "DELETE", 204);
    for (const { name, review, version } of archives) {
      if (oldServer && version === 3) {
        // Beta 4 must reject future formats without overwriting the file.
        await call("backups/preview", { password, name }, "POST", 400);
        continue;
      }
      const preview = await call("backups/preview", { password, name });
      if (!oldServer) assert.equal(preview.legacy, version === 2);
      assert.equal(
        preview.review,
        review,
        "Session, archive fingerprint and family serialization must agree",
      );
      // One original v2 media row or one personal favorite in v3.
      assert.equal(preview.accounts[0].media, 1);
    }
    if (phase === "rust") {
      await call(`media/${media}/favorite`, { favorite: true }, "PUT");
      await call("backups/schedule", { ...config, days: 2, keep: 1 }, "PUT");
    }
    const { files, schedule } = await call("backups");
    assert.equal(schedule.failed, false);
    assert.equal(schedule.days, phase === "beta4" ? 1 : 2);
    assert.equal(files.filter((s: string) => s.startsWith("auto-")).length, 1);
    if (phase === "rollback" || phase === "reupgrade") {
      assert.equal((await call("library?kind=favorites")).items[0]?.id, media);
      const original = cookie;
      await call("login", account);
      cookie = original;
    } else {
      const { name } = await call("backups", config);
      const { review } = await call("backups/preview", { password, name });
      archives.push({ name, review, version: oldServer ? 2 : 3 });
    }
  } finally {
    await server.close();
  }
}
console.log(
  (embedded ? "PGlite transfer. " : "PostgreSQL. ") +
    "Upgrade, rollback and re-upgrade preserved sessions, grants, playback, providers, schedules, supported archives and activity.",
);
