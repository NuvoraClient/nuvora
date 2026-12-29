import assert from "node:assert/strict";
import { mkdtemp } from "node:fs/promises";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { connect } from "../packages/database/index.ts";
import { token } from "./fixture-crypto.ts";
import { privateDatabase } from "./rust-installation.ts";
import { rustProcess } from "./rust-process.ts";

async function instance(t: TestContext, threshold: number) {
  const url = await privateDatabase();
  const root = process.env.NUVORA_HOME;
  assert.ok(root);
  const home = await mkdtemp(join(root, "diagnostics-"));
  const chunks: Buffer[] = [];
  const server = await rustProcess(
    process.cwd(),
    {
      NUVORA_DATABASE_URL: url,
      NUVORA_HOME: home,
      NUVORA_SLOW_QUERY_MS: String(threshold),
    },
    false,
    (chunk) => chunks.push(chunk),
  );
  let closed = false;
  const close = async () => {
    if (!closed) {
      closed = true;
      await server.close();
    }
  };
  t.after(close);
  const db = await connect(undefined, url, "existing");
  t.after(() => db.close());
  async function logs() {
    await close();
    const raw = Buffer.concat(chunks).toString();
    assert.doesNotMatch(raw, /secret|Bearer|postgres:|SELECT 1|INSERT INTO|Failing row/);
    return raw
      .trim()
      .split("\n")
      .map((line) => JSON.parse(line));
  }
  return { base: server.base, db, logs };
}

test("concurrent requests keep distinct IDs and redact failing SQL, URL and credentials", async (t) => {
  const { base, db, logs } = await instance(t, 0.001);
  await db.query("ALTER TABLE accounts RENAME TO accounts_hidden");
  const headers = {
    "request-id": "secret",
    authorization: "Bearer secret",
    cookie: "nuvora=secret",
  };
  const [failure, health] = await Promise.all([
    fetch(base + "/api/status?token=secret", { headers }),
    fetch(base + "/health", { headers }),
  ]);
  assert.equal(failure.status, 500);
  assert.deepEqual(await failure.json(), { error: "Nuvora Server could not complete the request" });
  assert.equal(health.status, 200);
  const id = failure.headers.get("x-request-id");
  assert.ok(id);
  assert.notEqual(id, health.headers.get("x-request-id"));
  const records = await logs();
  const errors = records.filter((r) => r.event === "server_error");
  assert.equal(errors.length, 1);
  const [entry] = errors;
  assert.equal(entry.requestId, id);
  assert.equal(entry.status, 500);
  assert.equal(entry.method, "GET");
  assert.equal(entry.route, "/api/status");
  assert.equal(entry.code, "42P01");
  assert.equal(entry.message, "Undefined table");
  assert.ok(entry.position > 0);
  const slow = records.find((r) => r.event === "slow_database" && r.requestId === id);
  assert.ok(slow);
  assert.equal(slow.queryCount, 1);
  assert.match(slow.query.queryId, /^[0-9a-f]{12}$/);
  assert.equal(slow.query.operation, "SELECT");
  assert.deepEqual(entry.query, slow.query);
});

test("zero disables slow warnings without hiding errors", async (t) => {
  const { base, db, logs } = await instance(t, 0);
  assert.equal((await fetch(base + "/health")).status, 200);
  await db.query("ALTER TABLE accounts RENAME TO accounts_hidden");
  assert.equal((await fetch(base + "/api/status")).status, 500);
  const records = await logs();
  assert.equal(records.filter((r) => r.event === "slow_database").length, 0);
  assert.equal(records.filter((r) => r.event === "server_error").length, 1);
});

test("transactional failures expose the check constraint and timings without driver details", async (t) => {
  const { base, db, logs } = await instance(t, 0.001);
  await db.query("ALTER TABLE profiles ADD CONSTRAINT block_signup CHECK (name <> 'secret')");
  const password = token();
  const response = await fetch(base + "/api/setup", {
    method: "POST",
    headers: { "content-type": "application/json", "x-nuvora": "1" },
    body: JSON.stringify({ username: "secret", password }),
  });
  assert.equal(response.status, 500);
  assert.deepEqual(await db.query("SELECT 1 FROM accounts"), []);
  const records = await logs();
  assert.ok(!JSON.stringify(records).includes(password));
  const id = response.headers.get("x-request-id");
  const entry = records.find((r) => r.event === "server_error" && r.requestId === id);
  assert.equal(entry.code, "23514");
  assert.equal(entry.constraint, "block_signup");
  assert.equal(entry.table, "profiles");
  assert.equal(entry.message, "Check constraint violation");
  const slow = records.find((r) => r.event === "slow_database" && r.requestId === id);
  assert.ok(slow.queryCount >= 2);
  assert.ok(slow.slowestMs <= slow.databaseMs);
});
