import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";
import type { TestContext } from "node:test";
import pg from "pg";
import { connect } from "../packages/database/index.ts";
import { token } from "../server/security.ts";

export async function rustInstallation(t: TestContext) {
  const url = process.env.NUVORA_TEST_DATABASE_URL;
  if (
    !url ||
    url !== process.env.NUVORA_DATABASE_URL ||
    new URL(url).hostname !== "127.0.0.1" ||
    new URL(url).pathname !== "/nuvora_test"
  )
    throw Error("Use rust-postgres.sh");
  const home = await mkdtemp(join(tmpdir(), "nv-rust-"));
  const key = token();
  const database = "test_" + token().slice(0, 16);
  const client = new pg.Client({ connectionString: url });
  await client.connect();
  try {
    await client.query("CREATE DATABASE " + database);
  } finally {
    await client.end();
  }
  const dest = new URL(url);
  dest.pathname = "/" + database;
  const server = spawn(process.env.NUVORA_RUST_BINARY ?? "target/debug/nuvora-server", [], {
    env: {
      ...process.env,
      NUVORA_PORT: "0",
      NUVORA_MEDIA_KEY: key,
      NUVORA_DATABASE_URL: dest.href,
      NUVORA_HOME: home,
    },
  });
  const exit = once(server, "exit");
  server.stderr.pipe(process.stderr);
  t.after(async () => {
    server.kill("SIGTERM");
    const [code] = await exit;
    await rm(home, { recursive: true, force: true });
    assert.equal(code, 0);
  });
  let base = "";
  for await (const line of createInterface({ input: server.stdout })) {
    const message = JSON.parse(line);
    if (message.service === "nuvora-server") {
      base = message.address;
      break;
    }
  }
  server.stdout.resume();
  assert.ok(base);
  const db = await connect(undefined, dest.href, "existing");
  t.after(() => db.close());
  async function api(
    cookie: string,
    path: string,
    body?: object | string,
    status = 200,
    method = body ? "POST" : "GET",
  ) {
    const res = await fetch(base + "/api/" + path, {
      method,
      headers: {
        cookie,
        "x-nuvora": "1",
        "content-type": typeof body === "string" ? "text/plain" : "application/json",
      },
      body: typeof body === "string" ? body : JSON.stringify(body),
    });
    const raw = await res.text();
    assert.equal(res.status, status, method + " " + path + " " + (res.ok ? "" : raw.slice(0, 100)));
    return path === "login"
      ? res.headers.getSetCookie()[0]?.split(";")[0]
      : raw
        ? JSON.parse(raw)
        : null;
  }
  return { db, key, api, base };
}
