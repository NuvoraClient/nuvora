import assert from "node:assert/strict";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import Fastify from "fastify";
import type { Database } from "../packages/database/index.ts";
import { ProviderStatus } from "../packages/providers/transport.ts";
import { createApp } from "../server/app.ts";
import { describeError, diagnostics } from "../server/diagnostics.ts";
import { Failure } from "../server/failure.ts";
import { token } from "../server/security.ts";

function database(): Database {
  return {
    query: async () => [],
    transaction: async (fn) => fn(async () => []),
    close: async () => {},
  };
}

test("server logs correlate concurrent failures and slow statements without request or driver data", async (t) => {
  const errors: string[] = [];
  const warnings: string[] = [];
  t.mock.method(console, "error", (line: string) => errors.push(line));
  t.mock.method(console, "warn", (line: string) => warnings.push(line));
  const db = database();
  db.query = async (sql) => {
    if (sql !== "SELECT 1") return [];
    await delay(8);
    throw Object.assign(
      new Error("postgres://private:secret@db/production", {
        cause: Object.assign(new Error("secret host"), { code: "ECONNRESET" }),
      }),
      {
        code: "23505",
        table: "media",
        constraint: "media_pkey",
        detail: "secret value",
        query: "SELECT secret",
        position: "31",
      },
    );
  };
  const app = await createApp(db, { key: token(), slowQueryMs: 1 });
  t.after(() => app.close());
  app.get("/example/:id", async () => {
    throw new Error("Missing playback reservation");
  });
  const headers = {
    "request-id": "secret",
    cookie: "nuvora=secret",
    authorization: "Bearer secret",
  };
  const [a, b] = await Promise.all(
    ["/health?token=secret", "/example/secret"].map((url) => app.inject({ url, headers })),
  );
  assert.ok(a && b);
  assert.equal(a.statusCode, 500);
  assert.deepEqual(a.json(), { error: "Nuvora Server could not complete the request" });
  assert.notEqual(a.headers["x-request-id"], b.headers["x-request-id"]);
  assert.equal(errors.length, 2);
  assert.equal(warnings.length, 1);
  assert.doesNotMatch(
    [...errors, ...warnings].join(" "),
    /secret|private|production|Bearer|postgres:|SELECT 1/,
  );
  const logs = errors.map((line) => JSON.parse(line));
  const entry = logs.find((log) => log.requestId === a.headers["x-request-id"]);
  assert.equal(entry.event, "server_error");
  assert.equal(entry.method, "GET");
  assert.equal(entry.route, "/health");
  assert.equal(entry.status, 500);
  assert.equal(entry.code, "23505");
  assert.equal(entry.constraint, "media_pkey");
  assert.equal(entry.message, "Unique constraint violation");
  assert.equal(entry.position, 31);
  assert.equal(entry.cause.code, "ECONNRESET");
  assert.ok(entry.frames.some((line: string) => line.startsWith("server/app.ts:")));
  const other = logs.find((log) => log.requestId === b.headers["x-request-id"]);
  assert.equal(other.route, "/example/:id");
  assert.equal(other.message, "Missing playback reservation");
  assert.equal(other.query, undefined);
  const slow = JSON.parse(warnings[0] ?? "");
  assert.equal(slow.event, "slow_database");
  assert.equal(slow.requestId, entry.requestId);
  assert.ok(slow.databaseMs >= 1);
  assert.equal(slow.queryCount, 1);
  assert.match(slow.query.queryId, /^[0-9a-f]{12}$/);
  assert.deepEqual(slow.query, entry.query);
});

test("unknown messages stay private and slow warnings can be disabled", async (t) => {
  const err = new Error("secret private title");
  err.cause = err;
  assert.doesNotMatch(JSON.stringify(describeError(err)), /secret|private title/);
  const db = database();
  db.query = async () => {
    await delay(5);
    return [];
  };
  const warn = t.mock.method(console, "warn", () => {});
  const app = await createApp(db, { key: token(), slowQueryMs: 0 });
  t.after(() => app.close());
  const response = await app.inject({ url: "/health" });
  assert.equal(response.statusCode, 200);
  assert.ok(response.headers["x-request-id"]);
  assert.equal(warn.mock.callCount(), 0);
});

test("slow requests include transactional queries and label the longest without disclosing values", async (t) => {
  const warnings: string[] = [];
  t.mock.method(console, "warn", (line: string) => warnings.push(line));
  const app = Fastify();
  t.after(() => app.close());
  const source = database();
  source.transaction = (fn) =>
    fn(async () => {
      await delay(10);
      return [];
    });
  const db = diagnostics(app, source, 1);
  app.get("/example", async () => {
    await db.query("SELECT 1");
    return db.transaction((q) => q("SELECT /* guide.groups */ $1, 'secret'", ["private"]));
  });
  const reply = await app.inject({ url: "/example" });
  assert.equal(reply.statusCode, 200);
  assert.equal(warnings.length, 1);
  assert.doesNotMatch(warnings.join(""), /private|secret/);
  const event = JSON.parse(warnings[0] ?? "");
  assert.equal(event.queryCount, 2);
  assert.equal(event.query.label, "guide.groups");
  assert.equal(event.requestId, reply.headers["x-request-id"]);
  assert.ok(event.slowestMs <= event.databaseMs);
});

test("provider failures preserve the upstream status behind a public error", () => {
  const info = describeError(
    new Failure(502, "Provider stream unavailable", { cause: new ProviderStatus(403) }),
  );
  assert.equal(info.message, "Provider stream unavailable");
  assert.equal((info.cause as Record<string, unknown>).providerStatus, 403);
});
