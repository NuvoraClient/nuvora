import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TestContext } from "node:test";
import pg from "pg";
import { connect } from "../packages/database/index.ts";
import type { ProviderJson } from "../packages/providers/transport.ts";
import { token } from "./fixture-crypto.ts";
import { providerFixture } from "./fixture-provider.ts";
import { rustHTTP } from "./rust-http.ts";
import { disposable, rustProcess } from "./rust-process.ts";

export async function privateDatabase() {
  const url = disposable();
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
  return dest.href;
}

export async function testApp(
  t: TestContext,
  options: { origin?: string; provider?: ProviderJson; cwd?: string; slowMs?: number } = {},
) {
  const url = await privateDatabase();
  const key = token();
  const root = process.env.NUVORA_HOME;
  assert.ok(root);
  const home = await mkdtemp(join(root, "instance-"));
  const config: Record<string, string> = {
    NUVORA_DATABASE_URL: url,
    NUVORA_HOME: home,
    NUVORA_MEDIA_KEY: key,
  };
  if (options.origin) config.NUVORA_ORIGIN = options.origin;
  if (options.slowMs !== undefined) config.NUVORA_SLOW_QUERY_MS = String(options.slowMs);
  if (options.provider) {
    assert.ok(process.env.NUVORA_FIXTURE_BINARY, "Use infrastructure/rust-fixtures.sh");
    const fixture = await providerFixture(options.provider);
    t.after(() => {
      fixture.close();
    });
    Object.assign(config, fixture.env, { NUVORA_RUST_BINARY: process.env.NUVORA_FIXTURE_BINARY });
  }
  const db = await connect(undefined, url);
  const app = await rustHTTP(db, config, options.cwd);
  t.after(() => app.close());
  return { db, app, key, url, home };
}

export async function rustInstallation(t: TestContext, archiveMiB?: number) {
  const url = await privateDatabase();
  const home = await mkdtemp(join(tmpdir(), "nv-rust-"));
  const key = token();
  const { base, close } = await rustProcess(process.cwd(), {
    NUVORA_DATABASE_URL: url,
    NUVORA_MEDIA_KEY: key,
    NUVORA_HOME: home,
    ...(archiveMiB ? { NUVORA_BACKUP_LIMIT_MIB: String(archiveMiB) } : {}),
  });
  t.after(async () => {
    try {
      await close();
    } finally {
      await rm(home, { recursive: true, force: true });
    }
  });
  const db = await connect(undefined, url, "existing");
  t.after(() => db.close());
  async function api(
    cookie: string,
    path: string,
    body?: object | string,
    status = 200,
    method = body ? "POST" : "GET",
    headers: Record<string, string> = {},
  ) {
    const res = await fetch(base + "/api/" + path, {
      method,
      headers: {
        cookie,
        "x-nuvora": "1",
        ...headers,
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
  return { db, key, api, base, home };
}
