import assert from "node:assert/strict";
import test from "node:test";
import { endpointProblem } from "../core/connections.ts";
import { token } from "./fixture-crypto.ts";
import { testApp } from "./rust-installation.ts";

test("SMB rejects traversal, external endpoints and direct routing", async () => {
  const endpoint = { url: "smb://nas/Movies", username: "reader", password: token() };
  assert.equal(endpointProblem("smb", endpoint, "full"), undefined);
  assert.ok(endpointProblem("smb", endpoint, "api"));
  for (const path of ["../private", "%2e%2e/private", "folder%2fother", "file:stream", "a\\b"])
    assert.ok(endpointProblem("smb", { ...endpoint, url: endpoint.url + "/" + path }, "full"));
});

const fixture = process.env.NUVORA_SMB_TEST_HOST;
test("signed SMB scans a private fixture, seeks and revokes an opaque URL", {
  skip: !fixture,
}, async (t) => {
  const { app } = await testApp(t, { origin: "https://nuvora.test" });
  let cookie = "";
  async function call(
    path: string,
    payload?: object,
    status = 200,
    method: "POST" | "GET" | "PUT" = payload ? "POST" : "GET",
  ) {
    const response = await app.inject({
      url: "/api/" + path,
      method,
      headers: { "x-nuvora": "1", cookie },
      payload,
    });
    assert.equal(response.statusCode, status, path + " " + response.body.slice(0, 100));
    if (path === "login") cookie = "nuvora=" + response.cookies[0]?.value;
    return response.body ? response.json() : null;
  }
  const login = { username: "admin", password: token() };
  await call("setup", login, 201);
  await call("login", login);
  const connection = {
    kind: "smb",
    label: "Films",
    lan: true,
    hours: 0,
    profiles: [(await call("me")).profileId],
    endpoint: { url: "smb://" + fixture + "/Films", username: "viewer", password: "fixture9" },
  };
  await call("admin/connections", { ...connection, lan: false }, 400);
  const saved = await call("admin/connections", connection);
  const path = "admin/connections/" + saved.id;
  await call(path + "/test", {});
  await call(path + "/refresh", {});
  const [entry] = (await call("library?kind=vod")).items;
  assert.equal(entry.title, "clip.mp4");
  const play = await call("media/" + entry.id + "/playback", {}, 201);
  assert.ok(!JSON.stringify(play).includes("smb"));
  const url = new URL(play.url).pathname;
  const read = (range: string) => app.inject({ url, headers: { range } });
  const response = await read("bytes=10-19");
  assert.equal(response.statusCode, 206);
  assert.equal(response.headers["content-range"], "bytes 10-19/8192");
  assert.equal(response.rawPayload.length, 10);
  assert.equal((await read("bytes=-12")).rawPayload.length, 12);
  assert.equal((await read("bytes=9000-")).statusCode, 416);
  await call("connections/" + saved.id + "/enabled", { enabled: false }, 200, "PUT");
  assert.equal((await read("bytes=0-")).statusCode, 404);
});
