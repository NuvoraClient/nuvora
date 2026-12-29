import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";

const origin = "http://127.0.0.1:8787";
let cookie = "";
async function call(
  path: string,
  payload?: unknown,
  status = 200,
  method = payload === undefined ? "GET" : "POST",
) {
  const response = await fetch(`${origin}/api/${path}`, {
    method,
    headers: { cookie, "x-nuvora": "1", "content-type": "application/json" },
    body: JSON.stringify(payload),
  });
  assert.equal(response.status, status, `${path} returned ${response.status}`);
  if (path === "login") cookie = response.headers.getSetCookie()[0]?.split(";")[0] ?? "";
  return response.json();
}
const user = { username: "viewer", password: randomBytes(32).toString("hex") };
await call("setup", { ...user, code: process.env.NUVORA_SETUP_CODE }, 201);
await call("login", user);
const profile = (await call("me")).profileId;
const endpoint = {
  url: `smb://${process.env.NUVORA_SMB_TEST_HOST}/Films`,
  username: "viewer",
  password: "fixture9",
};
const service = { kind: "smb", label: "Films", lan: true, hours: 0, profiles: [profile], endpoint };
const base = "admin/connections";
const saved = await call(base, service);
const path = `${base}/${saved.id}`;
assert.deepEqual(await call(`${path}/test`, {}), { reachable: true });
assert.deepEqual(await call(`${path}/refresh`, {}), { ok: true });
const library = async () => (await call("library?kind=vod")).items;
const items = await library();
assert.equal(items.length, 1);
const entry = items[0];
assert.equal(entry.title, "clip.mp4");
await call(`${path}/refresh`, {});
assert.equal((await library())[0].id, entry.id);
const play = await call(`media/${entry.id}/playback`, {}, 201);
assert.ok(!JSON.stringify(play).includes("smb"));
assert.equal(new URL(play.url).origin, origin);
const read = (range: string) => fetch(play.url, { headers: { range } });
const portion = await read("bytes=10-19");
assert.equal(portion.status, 206);
assert.equal(portion.headers.get("content-range"), "bytes 10-19/8192");
assert.equal((await portion.arrayBuffer()).byteLength, 10);
assert.equal((await (await read("bytes=-12")).arrayBuffer()).byteLength, 12);
assert.equal((await read("bytes=9000-")).status, 416);
assert.equal((await (await fetch(play.url)).arrayBuffer()).byteLength, 8192);
await call(`connections/${saved.id}/enabled`, { enabled: false }, 200, "PUT");
assert.equal((await read("bytes=0-")).status, 404);
for (const url of [
  "smb://127.0.0.1/Films",
  "smb://169.254.1.1/Films",
  "smb://1.1.1.1/Films",
  endpoint.url,
]) {
  const bad = await call(base, {
    ...service,
    label: "Denied",
    endpoint: { ...endpoint, url, password: "incorrect" },
  });
  await call(`${base}/${bad.id}/test`, {}, 502);
}
console.log(
  "Signed private SMB, reimport, relay, byte ranges, revocation and denied addresses passed.",
);
