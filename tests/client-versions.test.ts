import assert from "node:assert/strict";
import test from "node:test";
import { compatibility } from "../core/releases.ts";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { token } from "../server/security.ts";

test("server declares local compatibility and only admins can queue session-bound reminders", async (t) => {
  const rust = process.env.NUVORA_TEST_RUST === "1";
  const db = await connect(
    undefined,
    rust ? (await import("./rust-process.ts")).disposable() : process.env.NUVORA_TEST_DATABASE_URL,
  );
  const app = rust
    ? await (await import("./rust-http.ts")).rustHTTP(db, {})
    : await createApp(db, { key: token() });
  t.after(() => app.close());
  async function request(
    path: string,
    cookie = "",
    payload?: object,
    client?: string,
    expected = 200,
  ) {
    const res = await app.inject({
      method: payload ? "POST" : "GET",
      url: "/api/" + path,
      headers: {
        "x-nuvora": "1",
        cookie,
        ...(client ? { "x-nuvora-client": client } : {}),
      },
      payload,
    });
    assert.equal(res.statusCode, expected, res.body.slice(0, 300));
    return res;
  }
  const owner = { username: "owner", password: token() };
  const viewer = { username: "viewer", password: token() };
  const signIn = async (user: typeof viewer) =>
    "nuvora=" + (await request("login", "", user)).cookies[0]?.value;
  const native = "android/5/4";
  assert.deepEqual(
    (await request("status", "", undefined, "android/2/3")).json().clients,
    compatibility.clients,
  );
  await request("setup", "", owner, undefined, 201);
  const admin = await signIn(owner);
  await request("users", admin, viewer, undefined, 201);
  assert.equal(
    (await request("login", "", viewer, "android/3/4", 409)).json().code,
    "CLIENT_UNSUPPORTED",
  );
  for (const beta of [2, 3]) {
    const legacy = await app.inject({
      url: "/api/me",
      headers: { cookie: admin, "user-agent": "Nuvora Android/0.2.0-beta." + beta },
    });
    assert.equal(legacy.statusCode, beta === 2 ? 409 : 200);
  }
  const member = await signIn(viewer);
  const second = await signIn(viewer);
  assert.equal((await request("me", member, undefined, native)).json().apiVersion, 4);
  await request("home", member, undefined, "android/99/5", 409);
  const report = {
    platform: "android",
    version: "0.2.0-beta.4",
    build: 5,
    protocol: 4,
    latest: { version: "0.2.0-beta.5", build: 6 },
    checkedAt: Date.now(),
    result: "checked",
  };
  await request("devices/version", "", report, native, 401);
  await request("devices/version", member, { ...report, id: 1 }, native, 400);
  await request("devices/version", member, report, "android/6/4", 400);
  for (const c of [member, second]) await request("devices/version", c, report, native);
  const list = async () =>
    (await request("sync/devices", admin))
      .json()
      .filter((d: { username: string }) => d.username === "viewer");
  const rows = await list();
  assert.equal(rows.length, 2);
  assert.deepEqual(rows[0].client, report);
  const devices = rows.map((d: { id: number }) => d.id);
  const remind = "devices/remind-update";
  await request(remind, member, { devices }, undefined, 403);
  await request(remind, admin, { devices: [...devices, 10000] }, undefined, 409);
  assert.ok((await list()).every((d: { reminder: string | null }) => !d.reminder));
  assert.equal((await request(remind, admin, { devices })).json().queued, 2);
  await request(remind, admin, { devices }, undefined, 409);
  const check = async (c: string, acknowledge?: string) =>
    (await request("devices/version", c, { ...report, acknowledge }, native)).json().reminder;
  const first = await check(member);
  const other = await check(second);
  assert.ok(first && other && first !== other);
  assert.equal(await check(member, other), first);
  assert.equal(await check(member, first), null);
  assert.equal(await check(second), other);
  assert.equal(
    (await db.query("SELECT 1 FROM audit WHERE action LIKE '%update_reminder%'")).length,
    2,
  );
  await request(
    "devices/version",
    second,
    { ...report, build: 6, version: report.latest.version, result: "installed" },
    "android/6/4",
  );
  assert.ok((await list()).every((d: { reminder: string | null }) => !d.reminder));
  await request("logout", member, {}, "android/5/7", 204);
});
