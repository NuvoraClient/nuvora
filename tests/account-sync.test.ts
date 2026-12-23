import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { configurable } from "../core/customization.ts";
import { portable, validRecord } from "../core/sync.ts";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { token } from "../server/security.ts";

test("every Android sync preference is offered exactly once in templates", () => {
  assert.deepEqual([...configurable].sort(), Object.keys(portable).sort());
  assert.equal(validRecord("metadataProvider", "https://private/manifest.json"), false);
  assert.equal(validRecord("sourceOrder", ["ADDON:server-1", "ADDON:server-1"]), false);
  assert.equal(validRecord("sourceOrder", ["SERVER:https://private"]), false);
  assert.equal(validRecord("skipIntro", "always"), false);
  assert.ok(validRecord("metadataProvider", "addon:" + "A".repeat(43) + "="));
});

test("two installations reconcile offline edits, duplicates, locks and deleted records", async (t) => {
  const db = await connect();
  const app = await createApp(db, { key: token() });
  t.after(() => app.close());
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
});
