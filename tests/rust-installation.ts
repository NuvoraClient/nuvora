import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TestContext } from "node:test";
import pg from "pg";
import { connect } from "../packages/database/index.ts";
import { token } from "../server/security.ts";
import { disposable, rustProcess } from "./rust-process.ts";

export async function rustInstallation(t: TestContext) {
  const url = disposable();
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
  const { base, close } = await rustProcess(process.cwd(), {
    NUVORA_DATABASE_URL: dest.href,
    NUVORA_MEDIA_KEY: key,
    NUVORA_HOME: home,
  });
  t.after(async () => {
    try {
      await close();
    } finally {
      await rm(home, { recursive: true, force: true });
    }
  });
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
