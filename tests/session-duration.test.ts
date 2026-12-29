import assert from "node:assert/strict";
import test from "node:test";
import { token } from "./fixture-crypto.ts";
import { testApp } from "./rust-installation.ts";

test("failed account attempts share a bounded budget across simultaneous peers", async (t) => {
  const { app } = await testApp(t);
  const login = (username: string, id: number) =>
    app.inject({
      method: "POST",
      url: "/api/login",
      remoteAddress: "192.0.2." + id,
      headers: { "x-nuvora": "1" },
      payload: { username, password: token() },
    });
  const outcomes = await Promise.all(Array.from({ length: 11 }, (_, i) => login("member", i)));
  assert.equal(outcomes.filter((r) => r.statusCode === 429).length, 1);
  assert.equal(outcomes.filter((r) => r.statusCode === 401).length, 10);
  assert.equal((await login("other", 12)).statusCode, 401);
});

test("only opted-in native member sessions last 30 days, including paired devices", async (t) => {
  const { db, app } = await testApp(t);
  const owner = { username: "admin", password: token() };
  const member = { username: "viewer", password: token() };
  const native = {
    "user-agent": "Nuvora Android/0.2",
    "x-nuvora-installation": token().slice(0, 32),
    "x-nuvora-stay-signed-in": "1",
  };
  async function post(
    path: string,
    payload: object,
    headers: Record<string, string> = {},
    status = 200,
  ) {
    const res = await app.inject({
      method: "POST",
      url: "/api/" + path,
      headers: { "x-nuvora": "1", ...headers },
      payload,
    });
    assert.equal(res.statusCode, status, path);
    return res;
  }
  await post("setup", owner, {}, 201);
  const admin = await post("login", owner, native);
  assert.equal(admin.cookies[1]?.maxAge, 43200);
  await post("users", member, { cookie: "nuvora=" + admin.cookies[0]?.value }, 201);
  for (const headers of [
    {},
    { ...native, origin: "http://localhost:80" },
    { ...native, "sec-fetch-mode": "cors" },
    { ...native, "x-nuvora-stay-signed-in": "0" },
  ]) {
    const ordinary = await post("login", member, headers);
    assert.equal(ordinary.cookies[1]?.maxAge, 43200);
  }
  const login = await post("login", member, native);
  assert.equal(login.cookies[0]?.maxAge, 900);
  assert.equal(login.cookies[1]?.maxAge, 2592000);
  const code = (await post("pairing", {}, { cookie: "nuvora=" + login.cookies[0]?.value })).json()
    .code;
  const paired = await post("pairing/redeem", { code, username: "viewer" }, native);
  assert.equal(paired.cookies[1]?.maxAge, 2592000);
  await post("pairing/redeem", { code }, native, 401);
  const ref = { cookie: "nuvora_refresh=" + login.cookies[1]?.value };
  await db.query("UPDATE sessions SET expires=now()+interval '10 minutes' WHERE account=2");
  const rotated = await post("refresh", {}, ref, 204);
  assert.ok(Number(rotated.cookies[1]?.maxAge) <= 600);
  await post("refresh", {}, ref, 401);
  await post("refresh", {}, { cookie: "nuvora_refresh=" + rotated.cookies[1]?.value }, 401);
});
