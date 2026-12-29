import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import pg from "pg";
import { token } from "./fixture-crypto.ts";
import { disposable, rustProcess } from "./rust-process.ts";

const client = new pg.Client({ connectionString: disposable() });
await client.connect();
assert.equal(
  (await client.query("SELECT 1 FROM pg_tables WHERE schemaname='public' LIMIT 1")).rowCount,
  0,
);
const chunks: Buffer[] = [];
const password = token(),
  archivePassword = token(),
  secret = token();
const start = () =>
  rustProcess(process.cwd(), { NUVORA_SLOW_QUERY_MS: "0.001" }, false, (chunk) =>
    chunks.push(chunk),
  );
let app = await start();
let cookie = "";
async function request(
  path: string,
  payload?: unknown,
  expected = 200,
  method = payload === undefined ? "GET" : "POST",
) {
  const res = await fetch(app.base + "/api/" + path, {
    method,
    headers: {
      cookie,
      "x-nuvora": "1",
      "content-type": typeof payload === "string" ? "text/plain" : "application/json",
    },
    body: typeof payload === "string" ? payload : JSON.stringify(payload),
    signal: AbortSignal.timeout(30000),
  });
  assert.equal(res.status, expected, path);
  if (path === "login") cookie = res.headers.getSetCookie()[0]?.split(";")[0] ?? "";
  const body = await res.json();
  return { body, id: res.headers.get("x-request-id") };
}
try {
  const owner = { username: "restore", password };
  await request("setup", owner, 201);
  await request("login", owner);
  await request("playlist", "#EXTINF:120,Fixture\nhttps://media.invalid/movie/" + secret + ".mp4");
  const sections = ["activity"];
  const file = (await request("backups", { sections, secrets: false, password: archivePassword }))
    .body;
  const source = { password: archivePassword, name: file.name };
  const preview = (await request("backups/preview", source)).body;
  const restore = { ...source, review: preview.review, sections, replace: true };
  await request("media/1/favorite", { favorite: true }, 200, "PUT");
  const state = async () =>
    (await client.query("SELECT favorite,revision FROM media ORDER BY id")).rows;
  const before = await state();
  assert.equal(before[0].favorite, true);
  // Stop exactly the test connection that reached the post-update trigger.
  await client.query(`
 CREATE FUNCTION pause_write() RETURNS trigger LANGUAGE plpgsql AS $$
 BEGIN PERFORM pg_advisory_xact_lock(992314); RETURN NEW; END $$;
 CREATE TRIGGER pause_restore AFTER UPDATE ON media FOR EACH ROW EXECUTE FUNCTION pause_write();
 SELECT pg_advisory_lock(992314)`);
  const interrupted = request("backups/restore", restore, 500);
  let stopped = false;
  try {
    for (let i = 0; i < 600; i++) {
      const result = await client.query(
        "SELECT pg_terminate_backend(pid) AS stopped FROM pg_stat_activity WHERE datname=current_database() AND wait_event='advisory' AND pg_backend_pid()=ANY(pg_blocking_pids(pid)) AND query LIKE 'UPDATE media%'",
      );
      if (result.rows[0]?.stopped) {
        stopped = true;
        break;
      }
      await delay(25);
    }
  } finally {
    await client.query("SELECT pg_advisory_unlock(992314)");
  }
  const failed = await interrupted;
  assert.ok(stopped);
  assert.deepEqual(failed.body, { error: "Nuvora Server could not complete the request" });
  assert.deepEqual(await state(), before);
  await client.query("DROP TRIGGER pause_restore ON media; DROP FUNCTION pause_write()");
  const { body } = await request("library?q=" + secret);
  assert.equal(body.items.length, 0);
  await app.close();
  app = await start();
  assert.deepEqual(await state(), before);
  const result = (await request("backups/restore", restore)).body;
  assert.ok(result.recovery.startsWith("recovery-"));
  assert.equal((await state())[0].favorite, false);
  const logs = Buffer.concat(chunks).toString();
  for (const value of [secret, password, archivePassword, cookie.slice(7), restore.review])
    assert.ok(value && !logs.includes(value));
  const records = logs
    .split("\n")
    .filter(Boolean)
    .map((line) => {
      const record = JSON.parse(line);
      return record.fields ?? record;
    })
    .filter(Boolean);
  const failure = records.find((r) => r.event === "request" && r.request_id === failed.id);
  assert.equal(failure?.status, 500);
  assert.equal(failure?.route, "/api/backups/restore");
  assert.ok(
    records.some(
      (r) => r.event === "server_error" && r.requestId === failed.id && r.status === 500,
    ),
  );
  assert.ok(
    records.some(
      (r) =>
        r.event === "slow_database" &&
        r.requestId === failed.id &&
        r.queryCount > 1 &&
        /^[A-Z]+$/.test(r.query.operation),
    ),
  );
  console.log(
    "Restore interruption rolled back, restart and retry passed, correlated diagnostics excluded secrets",
  );
} finally {
  await app.close();
  await client.end();
}
