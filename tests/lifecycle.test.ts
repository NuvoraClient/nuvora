import assert from "node:assert/strict";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { decodeArchive, token } from "./fixture-crypto.ts";
import { testApp } from "./rust-installation.ts";

test("account, profile and shared provider lifetimes are independent", async (t) => {
  let requests = 0;
  let pause: (() => Promise<void>) | undefined;
  const fixture: import("../packages/providers/transport.ts").ProviderJson = async (
    _provider,
    path,
  ) => {
    if (path === "/api/folder/list") {
      requests++;
      await pause?.();
      return {
        status: "success",
        content: [{ type: "file", name: "North.mp4", size: 20, id: 14 }],
      };
    }
    throw Error("Unexpected request");
  };
  const { db, app } = await testApp(t, { origin: "https://nuvora.test", provider: fixture });
  async function call(
    cookie: string,
    path: string,
    body?: object | string,
    status = 200,
    method: "POST" | "PUT" | "GET" | "DELETE" = body === undefined ? "GET" : "POST",
  ) {
    const response = await app.inject({
      url: "/api/" + path,
      method,
      headers: {
        "x-nuvora": "1",
        cookie,
        ...(typeof body === "string" ? { "content-type": "text/plain" } : {}),
      },
      payload: body,
    });
    assert.equal(response.statusCode, status, path + " " + response.body.slice(0, 100));
    return path === "login"
      ? "nuvora=" + response.cookies[0]?.value
      : response.body
        ? response.json()
        : null;
  }
  const credentials = { username: "admin", password: token() };
  const owner = await call("", "setup", credentials, 201);
  const admin = await call("", "login", credentials);
  const drop = (cookie: string, path: string, status = 200) =>
    call(cookie, path, undefined, status, "DELETE");
  const add = async (username: string) => {
    const data = { username, password: token() };
    const { id } = await call(admin, "users", { ...data, newProfile: {} }, 201);
    return { id, cookie: await call("", "login", data) };
  };
  const shared = {
    label: "Everyone",
    kind: "addon",
    allProfiles: true,
    endpoint: { url: "https://addon.invalid/manifest.json" },
  };
  const service = await call(admin, "admin/connections", shared);
  const a = await add("member");
  const b = await add("other");
  const extra = await call(admin, "admin/profiles", { name: "Kids" });
  const guest = { username: "unassigned", password: token() };
  const empty = await call(admin, "users", guest, 201);
  const none = await call("", "login", guest);
  assert.deepEqual(await call(none, "profiles"), []);
  await call(none, "home", undefined, 403);
  await drop(admin, "users/" + empty.id);
  const family = { username: "shared-login", password: token() };
  await call(admin, "users", { ...family, grants: [{ profile: extra.id, revision: 9 }] }, 409);
  const linked = await call(
    admin,
    "users",
    { ...family, grants: [{ profile: extra.id, revision: 1 }] },
    201,
  );
  const session = await call("", "login", family);
  assert.equal((await call(session, "me")).profileId, extra.id);
  assert.equal((await call(session, "me")).canImport, false);
  await drop(admin, "users/" + linked.id);
  const assignments = async () =>
    (await call(admin, "admin/connections")).find((row: { id: number }) => row.id === service.id);
  const get = async (cookie: string) =>
    (await call(cookie, "connections")).items.find((row: { id: number }) => row.id === service.id);
  assert.deepEqual((await assignments()).profiles, [owner.id, a.id, b.id, extra.id]);
  assert.equal((await get(a.cookie)).allProfiles, true);
  await call(a.cookie, "connections", shared, 403);
  await call(a.cookie, "connections/" + service.id + "/enabled", { enabled: false }, 200, "PUT");
  assert.equal((await get(a.cookie)).enabled, false);
  assert.equal((await get(b.cookie)).enabled, true);
  await call(
    admin,
    "admin/connections/" + service.id,
    { ...shared, revision: 1, label: "Renamed" },
    200,
    "PUT",
  );
  assert.equal((await get(a.cookie)).enabled, false);
  const source = {
    label: "Personal",
    kind: "premiumize",
    endpoint: { url: "https://www.premiumize.me", key: token() },
    hours: 0,
  };
  const personal = await call(a.cookie, "connections", source);
  await call(
    admin,
    "admin/connections/" + personal.id,
    { ...source, allProfiles: true, revision: 1 },
    400,
    "PUT",
  );
  await call(admin, "admin/connections/" + personal.id + "/refresh", {});
  const movie = (await call(a.cookie, "library")).items[0];
  assert.equal(movie.title, "North.mp4");
  await call(a.cookie, "media/" + movie.id + "/progress", { seconds: 17, revision: 0 }, 200, "PUT");
  await call(a.cookie, "media/" + movie.id + "/favorite", { favorite: true }, 200, "PUT");
  await call(
    admin,
    "admin/profiles/" + a.id + "/access",
    { revision: 1, account: b.id, watch: true, settings: false, sources: false },
    200,
    "PUT",
  );
  await call(b.cookie, "profiles/" + a.id + "/unlock", {});
  const lease = await call(b.cookie, "folders/playback", {}, 201);
  await drop(a.cookie, "users/" + b.id, 403);
  await drop(admin, "users/" + owner.id, 403);
  await drop(admin, "users/" + a.id);
  await call(a.cookie, "me", undefined, 401);
  const saved = (await call(b.cookie, "library")).items[0];
  assert.equal(saved.id, movie.id);
  assert.equal(saved.seconds, 17);
  assert.equal(saved.favorite, true);
  assert.equal((await get(b.cookie)).enabled, false);
  const profiles = await call(admin, "admin/profiles");
  const kept = profiles.find((row: { id: number }) => row.id === a.id);
  assert.deepEqual(
    kept.access.map((x: { account: number }) => x.account),
    [b.id],
  );
  const again = await add("member");
  assert.notEqual(again.id, a.id);
  assert.equal((await call(again.cookie, "library")).items.length, 0);
  assert.equal((await get(again.cookie)).enabled, true);
  const removeProfile = "admin/profiles/" + a.id + "?revision=" + kept.revision;
  await drop(b.cookie, removeProfile, 403);
  await drop(admin, "admin/profiles/" + a.id + "?revision=2", 409);
  await drop(admin, removeProfile);
  assert.equal((await call(b.cookie, "me")).profileId, null);
  assert.equal(
    (await db.query("SELECT id FROM playbacks WHERE id=$1", [lease.playbackId])).length,
    0,
  );
  await call(b.cookie, "profiles/" + a.id + "/unlock", {}, 403);
  await call(b.cookie, "profiles/" + b.id + "/unlock", {});
  assert.equal((await get(b.cookie)).enabled, true);
  assert.equal((await db.query("SELECT * FROM media WHERE owner=$1", [a.id])).length, 0);
  assert.equal((await db.query("SELECT * FROM connections WHERE id=$1", [personal.id])).length, 0);
  assert.ok(!(await assignments()).profiles.includes(a.id));
  const history = await call(admin, "audit");
  assert.ok(history.some((row: { target: string }) => row.target === "Deleted user #" + a.id));
  assert.ok(history.some((row: { target: string }) => row.target === "Deleted profile #" + a.id));
  const options = { password: token(), secrets: true, sections: ["providers"] };
  const backup = await call(admin, "backups", options);
  const one = await call(admin, "backups", { ...options, username: "other" });
  const scoped = await decodeArchive(
    (await call(admin, "backups/" + one.name)).file,
    options.password,
  );
  assert.equal(scoped.accounts[0]?.connections?.[0]?.allProfiles, false);
  await drop(admin, "admin/connections/" + service.id + "?revision=2");
  const after = await add("future");
  const sourceFile = { name: backup.name, password: options.password };
  const { review } = await call(admin, "backups/preview", sourceFile);
  await call(admin, "backups/restore", {
    ...sourceFile,
    review,
    sections: options.sections,
    replace: true,
  });
  const restored = (await call(after.cookie, "connections")).items[0];
  assert.equal(restored.allProfiles, true);
  await call(
    admin,
    "admin/connections/" + restored.id,
    { ...shared, allProfiles: false, profiles: [b.id], revision: restored.revision },
    200,
    "PUT",
  );
  const later = await add("later");
  assert.equal((await call(later.cookie, "connections")).items.length, 0);
  assert.equal((await call(b.cookie, "connections")).items.length, 1);
  assert.equal((await call(after.cookie, "connections")).items.length, 0);

  const plan = { cron: "10 4 * * 1,3", zone: "Europe/Berlin" };
  await call(
    admin,
    "admin/connections",
    { ...source, hours: 1, schedule: { ...plan, cron: "* * * * * extra" } },
    400,
  );
  const feed = await call(admin, "admin/connections", {
    ...source,
    hours: 1,
    schedule: plan,
    allProfiles: true,
  });
  assert.deepEqual(
    (await call(later.cookie, "connections")).items.find(
      (row: { id: number }) => row.id === feed.id,
    ).schedule,
    plan,
  );
  await t.test(
    "concurrent shared refreshes fetch once and publish only completed catalogs",
    async () => {
      const reading = Promise.withResolvers<void>();
      const resume = Promise.withResolvers<void>();
      requests = 0;
      pause = async () => {
        reading.resolve();
        await resume.promise;
      };
      const first = call(admin, "admin/connections/" + feed.id + "/refresh", {});
      try {
        await Promise.race([reading.promise, first]);
        assert.equal(requests, 1);
        await call(admin, "admin/connections/" + feed.id + "/refresh", {}, 409);
        assert.equal((await call(b.cookie, "library")).items.length, 0);
        assert.equal((await call(later.cookie, "library")).items.length, 0);
      } finally {
        pause = undefined;
        resume.resolve();
        await first;
      }
      assert.equal(requests, 1);
      assert.equal((await call(b.cookie, "library")).items.length, 1);
      assert.equal((await call(later.cookie, "library")).items.length, 1);
      assert.deepEqual(await db.query("SELECT 1 FROM playlist_uploads"), []);
    },
  );
  await call(b.cookie, "connections/" + feed.id + "/enabled", { enabled: false }, 200, "PUT");
  await t.test(
    "scheduled refresh waits for the selected time and advances after publication",
    async () => {
      requests = 0;
      await app.restart();
      await delay(200);
      assert.equal(requests, 0);
      await db.query("UPDATE connections SET refresh_due=now()-interval '1 minute' WHERE id=$1", [
        feed.id,
      ]);
      await app.restart();
      await waitForPublication();
      assert.equal(requests, 1);
      await app.restart();
      await delay(200);
      assert.equal(requests, 1);
      assert.equal(
        (await db.query("SELECT id FROM connections WHERE refresh_due>now() AND id=$1", [feed.id]))
          .length,
        1,
      );
    },
  );
  const existing = await db.query(
    "SELECT owner,revision,enabled FROM playlists WHERE connection=$1 ORDER BY owner",
    [feed.id],
  );
  const newest = await add("newest");
  await app.restart();
  await waitForPublication();
  async function waitForPublication() {
    for (let i = 0; i < 200; i++) {
      const rows = await db.query(
        "SELECT 1 FROM connections c WHERE id=$1 AND lease IS NULL AND refresh_due>now() AND NOT EXISTS(SELECT 1 FROM profile_connections x WHERE x.connection=c.id AND NOT EXISTS (SELECT 1 FROM playlists p WHERE p.connection=c.id AND p.owner=x.profile))",
        [feed.id],
      );
      if (rows.length) return;
      await delay(50);
    }
    assert.fail("Scheduled refresh did not complete");
  }
  assert.equal((await call(newest.cookie, "library")).items[0].title, "North.mp4");
  assert.deepEqual(
    await db.query(
      "SELECT owner,revision,enabled FROM playlists WHERE connection=$1 AND owner<>$2 ORDER BY owner",
      [feed.id, newest.id],
    ),
    existing,
  );
  assert.equal((await call(b.cookie, "library")).items.length, 0);
  const before = (await call(newest.cookie, "library")).items[0];
  await call(
    newest.cookie,
    "media/" + before.id + "/progress",
    { seconds: 32, revision: 0 },
    200,
    "PUT",
  );
  await call(newest.cookie, "media/" + before.id + "/favorite", { favorite: true }, 200, "PUT");
  await drop(admin, "admin/connections/" + feed.id + "?revision=1");
  assert.equal((await call(newest.cookie, "library")).items.length, 0);
  const readded = await call(admin, "admin/connections", { ...source, allProfiles: true });
  await call(admin, "admin/connections/" + readded.id + "/refresh", {});
  const resumed = (await call(newest.cookie, "library")).items[0];
  assert.equal(resumed.seconds, 32);
  assert.equal(resumed.favorite, true);
  assert.equal((await call(later.cookie, "library")).items[0].seconds, 0);
});
