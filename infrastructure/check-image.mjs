// Runs beside the server in a disposable container. No external media.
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
const phase = process.env.PHASE;
// The containers have independent filesystems. Carry only the public API's
// encrypted export and preview token across installs, as an operator would.
const sections = ["library", "settings", "lists", "activity", "providers"];
async function exportBackup(label) {
  const { name } = await api("backups", { password: code, sections, secrets: true });
  const { file } = await api(`backups/${name}`);
  const { review } = await api("backups/preview", { password: code, file });
  assert.ok(review);
  writeFileSync(`/fixture/${label}.json`, JSON.stringify({ file, review }), { mode: 0o600 });
}
async function verifyBackup(label) {
  const { file, review } = JSON.parse(readFileSync(`/fixture/${label}.json`, "utf8"));
  const preview = await api("backups/preview", { password: code, file });
  assert.equal(preview.review, review);
  assert.equal(preview.secrets, true);
  assert.equal(preview.accounts.length, 1);
}
assert.equal((await fetch(base)).status, 200);
if (phase !== "setup") {
  cookie = readFileSync("/fixture/session", "utf8");
  assert.equal((await api("me")).username, credentials.username);
  const { items } = await api("library?kind=live");
  assert.equal(items.length, 1);
  const favorites = (await api("library?kind=favorites")).items;
  if (phase === "rollback" || phase === "reupgrade") assert.equal(favorites[0]?.id, items[0].id);
  else assert.equal(favorites.length, 0);
  await verifyBackup("original");
  if (phase === "upgrade") {
    await api(`media/${items[0].id}/favorite`, { favorite: true }, "PUT");
    await exportBackup("candidate");
  }
  // Schema 51 servers cannot import the candidate's version 3 backups.
  if (phase === "reupgrade") await verifyBackup("candidate");
  const connections = await api("admin/connections");
  assert.equal(connections.length, 1);
  const endpoint = await api(`admin/connections/${connections[0].id}/reveal`, {
    password: code,
  });
  assert.equal(new URL(endpoint.url).pathname, "/list");
  assert.equal((await api("devices")).length, 1);
  if (phase === "restore") await api("login", credentials);
  console.log(`Server ${phase} verified`);
} else {
  const address = Object.values(networkInterfaces())
    .flat()
    .find((i) => !i.internal && i.family === "IPv4").address;
  const fixture = `http://${address}:18787`;
  const clip = readFileSync("/fixture/fixture.ts");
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
    writeFileSync("/fixture/session", cookie, { mode: 0o600 });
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
    writeFileSync("/fixture/received.ts", received);
    await api(`playback/${play.playbackId}`, undefined, "DELETE");
    assert.equal((await fetch(play.url)).status, 404);
    await exportBackup("original");
    console.log(`Image proxy and revocation verified on ${process.arch}`);
  } finally {
    provider.close();
  }
}
