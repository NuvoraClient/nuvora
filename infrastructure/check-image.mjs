// Runs inside a disposable image on a dedicated network. No external media.
import assert from "node:assert/strict";
import { once } from "node:events";
import { readFileSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import { setTimeout as wait } from "node:timers/promises";

const base = "http://127.0.0.1:8787";
const code = process.env.NUVORA_SETUP_CODE;
const credentials = { username: "operator", password: code };
let cookie = "";
async function api(path, body, method = body ? "POST" : "GET") {
  const response = await fetch(`${base}/api/${path}`, {
    method,
    headers: { "X-Nuvora": "1", ...(body ? { "Content-Type": "application/json" } : {}), cookie },
    body: JSON.stringify(body),
  });
  assert.ok(response.ok, `${path} ${response.status}`);
  if (path === "login")
    cookie = response.headers
      .getSetCookie()
      .map((s) => s.split(";")[0])
      .join("; ");
  if (response.status !== 204) return response.json();
}
for (let n = 0; n < 60; n++) {
  if (
    await fetch(`${base}/health`).then(
      (r) => r.ok,
      () => false,
    )
  )
    break;
  await wait(1000);
}
assert.equal((await fetch(`${base}/health`)).status, 200);
if (process.env.RESTORED) {
  await api("login", credentials);
  assert.equal((await api("library?kind=live")).items.length, 1);
  const connections = await api("admin/connections");
  assert.equal(connections.length, 1);
  const endpoint = await api(`admin/connections/${connections[0].id}/reveal`, {
    password: code,
  });
  assert.equal(new URL(endpoint.url).pathname, "/list");
  assert.equal((await api("devices")).length, 1);
  console.log("Restored server verified");
} else {
  const address = Object.values(networkInterfaces())
    .flat()
    .find((i) => !i.internal && i.family === "IPv4").address;
  const fixture = `http://${address}:18787`;
  const clip = readFileSync("/tmp/fixture.ts");
  const provider = createServer((req, res) => {
    if (req.url === "/list") return res.end(`#EXTM3U\n#EXTINF:-1,Demo\n${fixture}/clip.ts\n`);
    assert.equal(req.url, "/clip.ts");
    res.setHeader("Content-Type", "video/mp2t");
    res.end(clip);
  });
  provider.listen(18787, address);
  await once(provider, "listening");
  try {
    const owner = await api("setup", { ...credentials, code });
    await api("login", credentials);
    const service = await api("admin/connections", {
      label: "Generated",
      kind: "m3u",
      profiles: [owner.id],
      lan: true,
      endpoint: { url: `${fixture}/list` },
    });
    await api(`admin/connections/${service.id}/refresh`, {});
    const item = (await api("library?kind=live")).items[0];
    const play = await api(`media/${item.id}/playback`, {});
    assert.equal(new URL(play.url).origin, base);
    const data = await fetch(play.url);
    assert.equal(data.status, 200);
    const received = Buffer.from(await data.arrayBuffer());
    assert.ok(clip.equals(received));
    writeFileSync("/tmp/received.ts", received);
    await api(`playback/${play.playbackId}`, undefined, "DELETE");
    assert.equal((await fetch(play.url)).status, 404);
    console.log(`Image proxy and revocation verified on ${process.arch}`);
  } finally {
    provider.close();
  }
}
