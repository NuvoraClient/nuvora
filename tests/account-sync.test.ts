import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import test from "node:test";
import { WebSocket } from "ws";
import { configurable } from "../core/customization.ts";
import { portable, validRecord } from "../core/sync.ts";
import { digest, token } from "./fixture-crypto.ts";
import { testApp } from "./rust-installation.ts";

test("every Android sync preference is offered exactly once in templates", () => {
  assert.deepEqual([...configurable].sort(), Object.keys(portable).sort());
  assert.equal(validRecord("metadataProvider", "https://private/manifest.json"), false);
  assert.equal(validRecord("sourceOrder", ["ADDON:server-1", "ADDON:server-1"]), false);
  assert.equal(validRecord("sourceOrder", ["SERVER:https://private"]), false);
  assert.equal(validRecord("skipIntro", "always"), false);
  for (const [name, value] of Object.entries({
    sourceReleaseOrder: ["Remux"],
    sourceIncludeRemux: 1,
    subtitleTypeOrder: ["Normal", "SDH", "SDH"],
    sourceMode: "Any",
    sourceQuality: 4320,
    sourceMaxHeight: -1,
    sourceAudio: "English",
    sourceCodec: "MP3",
    sourceHdr: "unknown",
    sourceWait: 30,
    sourceMaxGB: 0.001,
  }))
    assert.equal(validRecord(name, value), false, name);
  assert.ok(validRecord("sourceMaxGB", 0));
  assert.ok(validRecord("sourceWait", 0));
  assert.ok(validRecord("sourceAudio", ""));
  assert.ok(validRecord("metadataProvider", "addon:" + "A".repeat(43) + "="));
});

test("two installations reconcile offline edits, duplicates, locks and deleted records", async (t) => {
  const { db, app } = await testApp(t);
  async function api(
    cookie: string,
    path: string,
    body?: object,
    status = 200,
    method: "POST" | "PUT" | "GET" = body ? "POST" : "GET",
  ) {
    const res = await app.inject({
      method,
      url: "/api/" + path,
      headers: { cookie, "x-nuvora": "1" },
      payload: body,
    });
    assert.equal(res.statusCode, status, path + " " + res.body.slice(0, 120));
    return path === "login" ? "nuvora=" + res.cookies[0]?.value : res.body ? res.json() : null;
  }
  const owner = { username: "Owner", password: token() },
    user = { username: "Viewer", password: token() };
  await api("", "setup", owner, 201);
  const admin = await api("", "login", owner);
  const { id } = await api(admin, "users", { ...user, newProfile: {} }, 201);
  const a = await api("", "login", user),
    b = await api("", "login", user);
  const first = await api(a, "sync/snapshot");
  const { epoch } = first;
  const write = (name: string, value: unknown, base = 0) => ({
    name,
    value,
    base,
    id: randomUUID(),
  });
  const push = (cookie: string, ...edits: object[]) => api(cookie, "sync/push", { epoch, edits });
  const original = write("audio", "en");
  await push(a, original, write("forward", 15));
  const cursor = (await api(b, "sync/snapshot")).cursor;
  await push(b, write("audio", "fr"), write("rewind", 30));
  await push(a, original);
  const delta = await api(a, "sync/changes?after=" + cursor + "&epoch=" + epoch);
  assert.deepEqual(
    delta.records.map((r: { name: string; value: unknown }) => [r.name, r.value]),
    [
      ["audio", "fr"],
      ["rewind", 30],
    ],
  );
  assert.equal((await api(admin, "sync/snapshot")).records.length, 0);
  await api(admin, "users/" + id + "/appearance", { lockedTheme: "oled" }, 200, "PUT");
  assert.equal((await push(a, write("theme", "light"))).results[0].status, "locked");
  assert.equal((await api(b, "me")).theme, "oled");
  assert.equal((await api(admin, "admin/profiles/" + id + "/settings")).locks.theme, "oled");
  await api(
    admin,
    "admin/settings",
    { profile: id, mode: "lock", name: "theme", value: null },
    200,
    "PUT",
  );
  assert.equal((await api(b, "me")).lockedTheme, null);
  await api(a, "users/" + id + "/sync", { name: "autoplay", value: 0 }, 403, "PUT");
  await api(admin, "users/" + id + "/sync", { name: "autoplay", value: 0 }, 200, "PUT");
  assert.equal((await push(b, write("autoplay", 10))).results[0].status, "locked");
  assert.equal((await api(a, "sync/snapshot")).locks.autoplay, 0);
  const templates = "settings-templates";
  const settings = {
    clockFormat: "24-hour",
    theme: "light",
    small: true,
    language: "en-US",
    rows: ["movies", "series", "list", "newMovies", "newSeries"],
    tabs: ["home", "live", "movies", "series"],
    metadataProvider: "addon:server-3",
    sourceOrder: [
      "PLAYLIST:connection-7",
      "ADDON:server-3",
      "SERVER:direct-9",
      "FOLDER:",
      "CLOUD:",
    ],
    sourceMode: "Best match",
    sourceReleaseOrder: ["WEB-DL", "Remux", "Blu-ray", "WEBRip", "HDTV", "DVD", "Other", "Unknown"],
    sourceIncludeRemux: false,
    subtitleTypeOrder: ["SDH", "Normal", "Forced"],
    sourceQuality: 1080,
    sourceMaxHeight: 2160,
    sourceAudio: "de",
    sourceCodec: "AV1",
    sourceHdr: "HDR10+",
    sourceWait: 5,
    sourceMaxGB: 4.75,
    skipIntro: "AUTO",
    skipPreview: "OFF",
    skipRecap: "BUTTON",
    skipCredits: "BUTTON",
    accent: "#16AEDE",
    hero: false,
    shelves: [{ id: "movies", title: "Movies", source: "movies" }],
  };
  await api(a, templates, undefined, 403);
  await api(
    admin,
    templates,
    { action: "save", name: "Unsafe", settings: { startGroup: "https://private" } },
    400,
  );
  const template = await api(admin, templates, { action: "save", name: "Night", settings });
  const version = { id: template.id, revision: template.revision };
  await api(admin, templates, { ...version, action: "default", group: null });
  assert.deepEqual((await api(a, "sync/snapshot")).defaults, settings);
  await api(admin, templates, { ...version, action: "inherit", group: null });
  assert.deepEqual((await api(a, "sync/snapshot")).defaults, {});
  const apply = { ...version, members: [id] };
  await api(admin, templates, { ...apply, action: "preference" });
  assert.equal((await api(admin, templates + "/member/" + id)).accent, settings.accent);
  const saved = await api(admin, templates + "/member/" + id);
  for (const [key, value] of Object.entries(settings)) assert.deepEqual(saved[key], value);
  assert.equal((await api(b, "me")).theme, "light");
  await api(admin, templates, { ...apply, action: "lock" });
  assert.equal((await api(b, "me")).lockedTheme, "light");
  for (const result of (
    await push(
      b,
      write("skipIntro", "BUTTON"),
      write("metadataProvider", "auto"),
      write("sourceOrder", []),
      write("sourceMode", "Provider first"),
      write("sourceMaxGB", 0),
    )
  ).results)
    assert.equal(result.status, "locked");
  assert.equal((await push(b, write("hero", true))).results[0].status, "locked");
  await api(admin, templates, { ...apply, action: "release" });
  assert.equal((await push(b, write("hero", true))).results[0].status, "ok");
  assert.equal((await api(b, "me")).lockedTheme, null);
  await api(admin, templates, { ...apply, action: "reset" });
  assert.equal((await api(admin, templates + "/member/" + id)).theme, undefined);
  assert.equal((await api(admin, templates + "/member/" + id)).accent, undefined);
  await api(admin, templates, { ...apply, action: "lock", revision: 2 }, 409);
  await api(admin, templates, { ...apply, action: "lock", members: [id, 999] }, 409);
  assert.equal((await api(a, "sync/snapshot")).locks.hero, undefined);
  await api(admin, templates, { ...apply, action: "lock", whole: true });
  assert.equal((await push(a, write("radius", 12))).results[0].status, "locked");
  assert.equal((await push(a, write("expand", true))).results[0].status, "ok");
  await api(admin, templates, { ...apply, action: "release", whole: true });
  assert.equal((await push(a, write("radius", 12))).results[0].status, "ok");
  const list = "collection:" + randomUUID();
  await push(a, write(list, "Weekend"));
  await push(a, write(list, null, (await api(a, "sync/snapshot")).cursor));
  assert.equal((await push(b, write(list, "Stale"))).results[0].status, "stale");
  await api(a, "sync/push", { epoch, edits: [write("admin", true)] }, 400);
  await api(a, "sync/push", { epoch: randomUUID(), edits: [original] }, 409);
  await api(a, "sync/devices", undefined, 403);
  await api(a, "sync/changes?after=0&epoch=" + epoch);
  assert.equal(first.syncVersion, 8);
  const hide = `dismissed:${"a".repeat(64)}`;
  const checkpoint = "b".repeat(64);
  assert.equal(validRecord(hide, "https://source.invalid/"), false);
  assert.equal(validRecord("dismissed:movie", checkpoint), false);
  const hidden = (await push(a, write(hide, checkpoint))).results[0];
  assert.equal(hidden.status, "ok");
  assert.equal(
    (await api(b, "sync/snapshot")).records.find((record: { name: string }) => record.name === hide)
      .value,
    checkpoint,
  );
  assert.equal((await push(b, write(hide, null))).results[0].status, "stale");
  assert.equal((await push(b, write(hide, null, hidden.revision))).results[0].status, "ok");
  const legacy = await db.query("SELECT COUNT(*) FROM sync_receipts");
  const writer = randomUUID();
  const batch = { epoch, writer, sequence: 1, edits: [write("audio", "en")] };
  const submit = (body: object, status = 200) => api(a, "sync/push", body, status);
  await submit({ ...batch, sequence: undefined }, 400);
  await submit({ ...batch, edits: [...batch.edits, ...batch.edits] }, 400);
  await submit({ ...batch, sequence: 2 }, 409);
  await submit({ ...batch, edits: [write("unknown", false)] }, 422);
  const [accepted, retry] = await Promise.all([submit(batch), submit(batch)]);
  assert.deepEqual(retry, accepted);
  const revision = accepted.results[0].revision;
  await submit({ ...batch, edits: [write("audio", "fr")] }, 409);
  await submit({ ...batch, sequence: 3 }, 409);
  await submit({ ...batch, epoch: randomUUID() }, 409);
  const next = await submit({ ...batch, sequence: 2, edits: [write("audio", "fr")] });
  assert.equal(next.results[0].revision, revision + 1);
  await submit(batch, 409);
  assert.deepEqual(await db.query("SELECT sequence FROM sync_writers"), [{ sequence: 2 }]);
  assert.deepEqual(await db.query("SELECT COUNT(*) FROM sync_receipts"), legacy);
  assert.equal((await api(b, "sync/snapshot")).cursor, revision + 1);
});

test("sync invalidations authorize all sockets in one query and drop expired clients", {
  timeout: 15000,
}, async (t) => {
  const { db, app } = await testApp(t);
  await db.query("CREATE EXTENSION pg_stat_statements");
  const address = app.base;
  const account = { username: "Owner", password: token() };
  const login = async (route: string) =>
    app.inject({
      method: "POST",
      url: "/api/" + route,
      headers: { "x-nuvora": "1" },
      payload: account,
    });
  assert.equal((await login("setup")).statusCode, 201);
  const clients = [];
  for (let i = 0; i < 3; i++) {
    const access = (await login("login")).cookies[0]?.value;
    assert.ok(access);
    const cookie = "nuvora=" + access;
    const socket = new WebSocket(address.replace("http:", "ws:") + "/api/sync/events", {
      headers: { cookie },
    });
    assert.equal(String((await once(socket, "message"))[0]), "sync");
    clients.push({ socket, cookie, access });
  }
  const [first, second, expired] = clients;
  assert.ok(first && second && expired);
  await db.query("UPDATE sessions SET access_expires=now() WHERE digest=$1", [
    digest(expired.access),
  ]);
  const notices = Promise.all([
    once(first.socket, "message"),
    once(second.socket, "message"),
    once(expired.socket, "close"),
  ]);
  const headers = { cookie: first.cookie, "x-nuvora": "1" };
  const { epoch } = (await app.inject({ url: "/api/sync/snapshot", headers })).json();
  const response = await app.inject({
    method: "POST",
    url: "/api/sync/push",
    headers,
    payload: { epoch, edits: [{ id: randomUUID(), base: 0, name: "audio", value: "en" }] },
  });
  assert.equal(response.statusCode, 200);
  const [a, b] = await notices;
  assert.equal(String(a[0]), "sync");
  assert.equal(String(b[0]), "sync");
  first.socket.close();
  second.socket.close();
  const queries = await db.query(`SELECT sum(calls)::int AS calls FROM pg_stat_statements
    WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())
    AND query LIKE 'SELECT s.digest,s.profile FROM sessions%ANY%'`);
  assert.deepEqual(queries, [{ calls: 1 }]);
});
