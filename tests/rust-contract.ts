// This script only runs against a new database created by rust-postgres.sh.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { createInterface } from "node:readline";
import pg from "pg";
import { migrations } from "../packages/database/schema.ts";
import { matches, token } from "../server/security.ts";

const url = process.env.NUVORA_TEST_DATABASE_URL;
if (
  !url ||
  url !== process.env.NUVORA_DATABASE_URL ||
  new URL(url).pathname !== "/nuvora_test" ||
  new URL(url).hostname !== "127.0.0.1"
)
  throw Error("Use infrastructure/rust-postgres.sh");
const db = new pg.Client({ connectionString: url });
await db.connect();
const binary = process.env.NUVORA_RUST_BINARY ?? "target/debug/nuvora-server";
const code = token();
const owner = { username: "operator", password: token() };
function launch(...args: string[]) {
  const child = spawn(binary, args, {
    env: { ...process.env, NUVORA_SETUP_CODE: code, NUVORA_PORT: "0" },
  });
  child.stderr.pipe(process.stderr);
  return child;
}
async function start() {
  const child = launch();
  const lines = createInterface({ input: child.stdout });
  const exit = once(child, "exit");
  try {
    for await (const line of lines) {
      const result = JSON.parse(line);
      if (result.service === "nuvora-server") {
        child.stdout.resume();
        return {
          base: result.address as string,
          async stop() {
            child.kill("SIGTERM");
            assert.equal((await exit)[0], 0);
          },
        };
      }
    }
  } finally {
    lines.close();
  }
  throw Error("Server failed to start");
}
function client(base: string) {
  return async (
    path: string,
    status = 200,
    payload?: unknown,
    cookie = "",
    method = payload === undefined ? "GET" : "POST",
    headers: Record<string, string> = {},
  ) => {
    const response = await fetch(base + path, {
      method,
      headers: { cookie, "x-nuvora": "1", "content-type": "application/json", ...headers },
      body: payload === undefined ? undefined : JSON.stringify(payload),
    });
    const text = await response.text();
    assert.equal(response.status, status, `${method} ${path} returned ${response.status}`);
    assert.ok(response.headers.get("x-request-id"));
    assert.equal(response.headers.get("cache-control"), "no-store");
    const fields = response.headers.getSetCookie();
    return {
      body: text ? JSON.parse(text) : null,
      fields,
      cookie: fields.map((c) => c.split(";")[0]).join("; "),
    };
  };
}
try {
  const tables = await db.query("SELECT tablename FROM pg_tables WHERE schemaname='public'");
  assert.equal(tables.rowCount, 0, "Refusing populated database");
  const first = await start();
  let previous = "";
  try {
    assert.deepEqual(
      (await db.query("SELECT version FROM migrations ORDER BY version")).rows.map(
        (r) => r.version,
      ),
      migrations.map((_, i) => i + 1),
    );
    const call = client(first.base);
    assert.deepEqual((await call("/health")).body, { status: "ok" });
    const api = (await call("/api/openapi.json")).body;
    console.log(
      "Registered HTTP operations",
      Object.values(api.paths as Record<string, object>).flatMap(Object.keys).length,
    );
    assert.equal((await call("/api/status")).body.setupRequired, true);
    await call("/api/setup", 403, owner);
    await call("/api/setup", 403, { ...owner, code }, "", "POST", {
      origin: "https://invalid.example",
    });
    await call("/api/setup", 400, { ...owner, code, admin: true });
    const { body: user } = await call("/api/setup", 201, { ...owner, code });
    assert.equal(user.admin, true);
    assert.ok(
      await matches(
        owner.password,
        (await db.query("SELECT password FROM accounts WHERE admin")).rows[0].password,
      ),
    );
    await call("/api/setup", 409, { ...owner, code });
    await call("/api/login", 401, { ...owner, password: token() });
    const session = await call("/api/login", 200, owner);
    assert.equal(session.fields.length, 2);
    assert.ok(session.fields.every((f) => f.includes("HttpOnly") && f.includes("SameSite=Strict")));
    assert.equal(session.body.profileId, user.id);
    const { cookie } = session;
    assert.equal((await call("/api/me", 200, undefined, cookie)).body.syncVersion, 5);
    await call("/api/me", 409, undefined, cookie, "GET", { "x-nuvora-client": "android/3/4" });
    await call("/api/me", 401, undefined, cookie, "GET", { "x-nuvora-account": "99" });
    const pair = (await call("/api/pairing", 200, {}, cookie)).body;
    assert.ok((await call("/api/pairing/status", 200, pair, cookie)).body.remaining > 0);
    assert.equal((await call("/api/pairing/preview", 200, pair)).body.username, owner.username);
    await call("/api/pairing/redeem", 409, pair, cookie);
    const redeemed = await call("/api/pairing/redeem", 200, pair);
    await call("/api/pairing/redeem", 401, pair);
    const rotated = await call("/api/refresh", 204, {}, redeemed.cookie);
    await call("/api/me", 200, undefined, rotated.cookie);
    await call("/api/refresh", 401, {}, redeemed.cookie);
    await call("/api/me", 401, undefined, rotated.cookie);
    const another = (await call("/api/pairing", 200, {}, cookie)).body;
    assert.equal((await call("/api/pairing/cancel", 200, another, cookie)).body.cancelled, true);
    previous = cookie;
  } finally {
    await first.stop();
  }
  const second = await start();
  try {
    const call = client(second.base);
    await call("/api/me", 200, undefined, previous);
    await call("/api/logout", 204, {}, previous);
    await call("/api/me", 401, undefined, previous);
  } finally {
    await second.stop();
  }
  const password = token();
  const recovery = launch("recover-owner", owner.username);
  recovery.stdin.end(`${password}\n${password}\n`);
  assert.equal((await once(recovery, "exit"))[0], 0);
  assert.ok(
    await matches(
      password,
      (await db.query("SELECT password FROM accounts WHERE admin")).rows[0].password,
    ),
  );
  await db.query("INSERT INTO migrations VALUES(52)");
  assert.notEqual((await once(launch(), "exit"))[0], 0);
  await db.query("DELETE FROM migrations WHERE version=50");
  assert.notEqual((await once(launch(), "exit"))[0], 0);
  assert.equal((await db.query("SELECT max(version) AS n FROM migrations")).rows[0].n, 52);
  console.log(
    "PostgreSQL migration, authentication, rotation, pairing, restart and recovery passed",
  );
} finally {
  await db.end();
}
