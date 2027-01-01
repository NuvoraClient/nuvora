// This script only runs against a new database created by rust-postgres.sh.
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { readFile } from "node:fs/promises";
import { createInterface } from "node:readline";
import pg from "pg";
import { WebSocket } from "ws";
import { migrations, postgresMigrations } from "../packages/database/schema.ts";
import { digest, matches, token, vault } from "./fixture-crypto.ts";

const url = process.env.NUVORA_TEST_DATABASE_URL;
if (
  !url ||
  url !== process.env.NUVORA_DATABASE_URL ||
  new URL(url).pathname !== "/nuvora_test" ||
  new URL(url).hostname !== "127.0.0.1"
)
  throw Error("Use infrastructure/rust-postgres.sh");
const db = new pg.Client({ connectionString: url });
await db.connect();
const member = { username: "viewer", password: token() };
const binary = process.env.NUVORA_RUST_BINARY ?? "target/debug/nuvora-server";
const code = token();
const owner = { username: "operator", password: token() };
const reference = process.argv.includes("--node");
function launch(...args: string[]) {
  const command = reference ? process.execPath : binary;
  const argv = reference ? [`dist/beta4/server/${args[0] ?? "main"}.ts`, ...args.slice(1)] : args;
  const child = spawn(command, argv, {
    env: { ...process.env, NUVORA_SETUP_CODE: code, NUVORA_PORT: "0" },
  });
  if (!process.argv.includes("--quiet")) child.stderr.pipe(process.stderr);
  return child;
}
async function start() {
  const child = launch();
  const lines = createInterface({ input: child.stdout });
  const exit = once(child, "exit");
  try {
    for await (const line of lines) {
      const result = JSON.parse(line);
      if (result.service === "nuvora-server") {
        child.stdout.resume();
        return {
          base: result.address as string,
          async stop() {
            child.kill("SIGTERM");
            assert.equal((await exit)[0], 0);
          },
        };
      }
    }
  } finally {
    lines.close();
  }
  throw Error("Server failed to start");
}
function client(base: string) {
  return async (
    path: string,
    status = 200,
    payload?: unknown,
    cookie = "",
    method = payload === undefined ? "GET" : "POST",
    headers: Record<string, string> = {},
  ) => {
    const response = await fetch(base + path, {
      method,
      headers: {
        cookie,
        "x-nuvora": "1",
        ...(payload === undefined ? {} : { "content-type": "application/json" }),
        ...headers,
      },
      body:
        payload === undefined
          ? undefined
          : typeof payload === "string"
            ? payload
            : JSON.stringify(payload),
    });
    const text = await response.text();
    assert.equal(response.status, status, `${method} ${path} returned ${response.status}`);
    assert.ok(response.headers.get("x-request-id"));
    assert.equal(
      response.headers.get("cache-control"),
      method === "POST" && status === 200 && /\/(direct|direct-activity)$/.test(path)
        ? "private, no-store"
        : "no-store",
    );
    const fields = response.headers.getSetCookie();
    return {
      body: text ? JSON.parse(text) : null,
      fields,
      cookie: fields.map((c) => c.split(";")[0]).join("; "),
    };
  };
}
try {
  const tables = await db.query("SELECT tablename FROM pg_tables WHERE schemaname='public'");
  assert.equal(tables.rowCount, 0, "Refusing populated database");
  const first = await start();
  let retry: unknown, receipt: unknown;
  const socket = async (cookie: string) => {
    const ws = new WebSocket(`${first.base.replace("http:", "ws:")}/api/sync/events`, {
      headers: { cookie },
      origin: first.base,
    });
    assert.equal(
      String((await once(ws, "message", { signal: AbortSignal.timeout(5000) }))[0]),
      "sync",
    );
    return ws;
  };
  let previous = "";
  try {
    assert.deepEqual(
      (await db.query("SELECT version FROM migrations ORDER BY version")).rows.map(
        (r) => r.version,
      ),
      (reference ? migrations : postgresMigrations).map((_, i) => i + 1),
    );
    const call = client(first.base);
    assert.deepEqual((await call("/health")).body, { status: "ok" });
    const html = await fetch(first.base);
    assert.equal(html.status, 200);
    assert.equal(html.headers.get("cache-control"), "public, max-age=0");
    assert.ok(html.headers.get("content-security-policy")?.includes("frame-ancestors 'none'"));
    const bundle = (await html.text()).match(/src="(\/assets\/[^"]+\.js)"/)?.[1];
    assert.ok(bundle);
    for (const encoding of ["gzip", "br"]) {
      const response: Response = await fetch(first.base + bundle, {
        headers: { "accept-encoding": encoding },
      });
      assert.equal(response.headers.get("cache-control"), "public, max-age=31536000, immutable");
      assert.equal(response.headers.get("content-encoding"), encoding);
      assert.ok((await response.text()).length > 1000);
    }
    const api = (await call("/api/openapi.json")).body;
    const baseline = JSON.parse(
      await readFile(new URL("../server/src/openapi.json", import.meta.url), "utf8"),
    );
    if (reference) {
      for (const path of Object.keys(baseline.paths)) {
        if (path.startsWith("/api/watch-parties")) delete baseline.paths[path];
      }
      delete baseline.paths["/api/playlists/{id}/comparison"];
      delete baseline.paths["/api/library/matches"];
      delete baseline.paths["/api/guide/counts"];
      delete baseline.paths["/api/admin/connections/{id}/refresh-job"];
      delete baseline.paths["/api/admin/refresh-jobs"];
      const backup = baseline.paths["/api/backups/{name}"].get;
      backup.parameters = backup.parameters.filter(
        (param: { name: string }) => param.name !== "download",
      );
      backup.responses["200"].description = "Default Response";
      assert.deepEqual(api, baseline);
      const archived = new URL("../dist/beta4/", import.meta.url);
      const { archive } = await import(new URL("server/fixture-schema.ts", archived).href);
      const { z } = await import(new URL("node_modules/zod/index.js", archived).href);
      assert.deepEqual(
        JSON.parse(
          await readFile(new URL("../server/src/backups/schema.json", import.meta.url), "utf8"),
        ),
        z.toJSONSchema(archive, { io: "input" }),
      );
    }
    assert.deepEqual(api.paths, baseline.paths);
    console.log(
      "Registered HTTP operations",
      Object.values(api.paths as Record<string, object>).flatMap(Object.keys).length,
    );
    assert.equal((await call("/api/status")).body.setupRequired, true);
    await call("/api/setup", 403, owner);
    await call("/api/setup", 403, { ...owner, code }, "", "POST", {
      origin: "https://invalid.example",
    });
    await call("/api/setup", 400, { ...owner, code, admin: true });
    const { body: user } = await call("/api/setup", 201, { ...owner, code });
    assert.equal(user.admin, true);
    assert.ok(
      await matches(
        owner.password,
        (await db.query("SELECT password FROM accounts WHERE admin")).rows[0].password,
      ),
    );
    await call("/api/setup", 409, { ...owner, code });
    await call("/api/login", 401, { ...owner, password: token() });
    const session = await call("/api/login", 200, owner);
    assert.equal(session.fields.length, 2);
    assert.ok(session.fields.every((f) => f.includes("HttpOnly") && f.includes("SameSite=Strict")));
    assert.equal(session.body.profileId, user.id);
    const { cookie } = session;
    assert.equal(
      (await call("/api/me", 200, undefined, cookie)).body.syncVersion,
      reference ? 5 : 9,
    );
    await call("/api/me", 409, undefined, cookie, "GET", { "x-nuvora-client": "android/3/4" });
    await call("/api/me", 401, undefined, cookie, "GET", { "x-nuvora-account": "99" });
    const pair = (await call("/api/pairing", 200, {}, cookie)).body;
    assert.ok((await call("/api/pairing/status", 200, pair, cookie)).body.remaining > 0);
    assert.equal((await call("/api/pairing/preview", 200, pair)).body.username, owner.username);
    await call("/api/pairing/redeem", 409, pair, cookie);
    const redeemed = await call("/api/pairing/redeem", 200, pair);
    await call("/api/pairing/redeem", 401, pair);
    const rotated = await call("/api/refresh", 204, {}, redeemed.cookie);
    await call("/api/me", 200, undefined, rotated.cookie);
    await call("/api/refresh", 401, {}, redeemed.cookie);
    await call("/api/me", 401, undefined, rotated.cookie);
    const another = (await call("/api/pairing", 200, {}, cookie)).body;
    assert.equal((await call("/api/pairing/cancel", 200, another, cookie)).body.cancelled, true);
    const viewer = (
      await call(
        "/api/users",
        201,
        { ...member, newProfile: { name: "Living room", pin: "3425", sources: false } },
        cookie,
      )
    ).body;
    const account = `/api/users/${viewer.id}`;
    await call("/api/users", 409, member, cookie);
    await call("/api/users", 400, { ...member, admin: true }, cookie);
    assert.equal((await call("/api/users", 200, undefined, cookie)).body.length, 2);
    assert.equal(
      (await call("/api/users/page?q=VI&page=4", 200, undefined, cookie)).body.items[0].id,
      viewer.id,
    );
    await call(`${account}/device-limit`, 400, { deviceLimit: 0 }, cookie, "PUT");
    await call(`${account}/device-limit`, 200, { deviceLimit: 1 }, cookie, "PUT");
    await call(`${account}/playback-limit`, 200, { playbackLimit: 2 }, cookie, "PUT");
    const viewerSession = await call("/api/login", 200, member);
    const viewerCookie = viewerSession.cookie;
    assert.equal(viewerSession.body.profileId, null);
    await call("/api/login", 409, member);
    await call("/api/users", 403, undefined, viewerCookie);
    await call("/api/admin/profiles", 403, undefined, viewerCookie);
    const self = (await call("/api/devices", 200, undefined, viewerCookie)).body[0];
    const sessionPath = `/api/devices/${self.id}`;
    assert.equal(self.current, true);
    await call(sessionPath, 404, undefined, viewerCookie, "DELETE");
    await call(`${sessionPath}/name`, 200, { name: "Bedroom TV" }, viewerCookie, "PUT");
    const report = {
      platform: "android",
      build: 5,
      protocol: 4,
      version: "0.2.0-beta.4",
      result: "checked",
      latest: { version: "0.2.0-beta.5", build: 6 },
      checkedAt: 123456789,
    };
    const clientHeaders = { "x-nuvora-client": "android/5/4" };
    await call("/api/devices/version", 400, report, viewerCookie);
    await call("/api/devices/version", 200, report, viewerCookie, "POST", clientHeaders);
    await call("/api/devices/remind-update", 403, { devices: [self.id] }, viewerCookie);
    await call("/api/devices/remind-update", 200, { devices: [self.id] }, cookie);
    await call("/api/devices/remind-update", 409, { devices: [self.id] }, cookie);
    const selected = (await call(`${account}/devices`, 200, undefined, cookie)).body[0];
    assert.equal(selected.name, "Bedroom TV");
    assert.ok(selected.reminder);
    assert.equal(
      (
        await call(
          "/api/devices/version",
          200,
          { ...report, acknowledge: selected.reminder },
          viewerCookie,
          "POST",
          clientHeaders,
        )
      ).body.reminder,
      null,
    );
    const playback = async () =>
      (
        await db.query(
          "INSERT INTO playbacks(device,expires) VALUES ($1,now()+interval '1 minute') RETURNING id",
          [self.id],
        )
      ).rows[0].id;
    const old = await playback();
    const stop = `${sessionPath}/stop-playback`;
    await call(stop, 409, { activePlaybacks: 1, lastPlaybackId: old + 1 }, viewerCookie);
    await call(stop, 204, { activePlaybacks: 1, lastPlaybackId: old }, viewerCookie);
    await call(
      `${account}/devices/${self.id}/stop-playback`,
      204,
      { activePlaybacks: 1, lastPlaybackId: await playback() },
      cookie,
    );
    const extraDevice = await call("/api/login", 200, owner);
    const review = (await call("/api/devices", 200, undefined, cookie)).body.find(
      (v: { current: boolean }) => v.current,
    ).signOutReview;
    await call("/api/devices/sign-out-others", 204, { review }, cookie);
    await call("/api/me", 401, undefined, extraDevice.cookie);
    await call("/api/audit", 403, undefined, viewerCookie);
    await call("/api/overview", 403, undefined, viewerCookie);
    const overview = (await call("/api/overview", 200, undefined, cookie)).body;
    assert.equal(overview.accounts.total, 2);
    assert.ok(overview.memoryBytes > 0);
    assert.ok(overview.storage.totalBytes > 0);
    assert.equal(overview.accounts.devices, 2);
    const history = (await call("/api/audit", 200, undefined, cookie)).body;
    assert.ok(history.some((v: { description: string }) => v.description === "Created account"));
    assert.ok(
      history.some((v: { description: string }) =>
        v.description.startsWith("Sent an update reminder"),
      ),
    );
    assert.ok(
      (await call(`/api/audit?before=${history[0].id}`, 200, undefined, cookie)).body.length <
        history.length,
    );
    const profiles = (await call("/api/profiles", 200, undefined, viewerCookie)).body;
    const { id: profileId } = profiles[0];
    assert.equal(profiles[0].sources, false);
    const unlock = `/api/profiles/${profileId}/unlock`;
    await call(unlock, 403, { pin: "1111" }, viewerCookie);
    assert.equal(
      (await call(unlock, 200, { pin: "3425" }, viewerCookie)).body.profileId,
      profileId,
    );
    const appearance = "/api/settings/appearance";
    await call("/api/settings/defaults/appearance", 200, { defaultTheme: "dark" }, cookie, "PUT");
    await call(appearance, 200, { theme: "light" }, viewerCookie, "PUT");
    await call(`${account}/appearance`, 200, { lockedTheme: "oled" }, cookie, "PUT");
    await call(appearance, 403, { theme: "dark" }, viewerCookie, "PUT");
    assert.equal((await call("/api/me", 200, undefined, viewerCookie)).body.theme, "oled");
    await call(`${account}/appearance`, 200, undefined, cookie, "DELETE");
    const group = (await call("/api/groups", 201, { name: "Group", theme: "light" }, cookie)).body;
    await call("/api/groups", 409, { name: "GROUP", theme: "dark" }, cookie);
    await call(`/api/groups/${group.id}`, 200, { name: "House", theme: "oled" }, cookie, "PUT");
    assert.equal((await call("/api/groups", 200, undefined, cookie)).body[0].name, "House");
    await call(`${account}/group`, 200, { groupId: group.id }, cookie, "PUT");
    assert.equal((await call("/api/me", 200, undefined, viewerCookie)).body.theme, "oled");
    await call(`/api/groups/${group.id}`, 204, undefined, cookie, "DELETE");
    const templates = "/api/appearance-templates";
    const style = { name: "Evening", mode: "lock", theme: "dark" };
    const template = (await call(templates, 201, style, cookie)).body;
    assert.equal((await call(templates, 200, undefined, cookie)).body[0].id, template.id);
    const templatePath = `${templates}/${template.id}`;
    await call(templatePath, 200, { ...style, revision: 1, theme: "light" }, cookie, "PUT");
    await call(`${templatePath}/apply`, 409, { members: [viewer.id], revision: 1 }, cookie);
    await call(`${templatePath}/apply`, 200, { members: [viewer.id], revision: 2 }, cookie);
    assert.equal((await call("/api/me", 200, undefined, viewerCookie)).body.lockedTheme, "light");
    await call(`${templatePath}?revision=2`, 204, undefined, cookie, "DELETE");
    await call(
      `${account}/appearance/copy`,
      400,
      { members: [viewer.id], preferredTheme: null },
      cookie,
    );
    await call("/api/profiles/lock", 200, {}, viewerCookie);
    const directory = (await call("/api/admin/profiles", 200, undefined, cookie)).body;
    assert.equal(directory.length, 2);
    const shared = (await call("/api/admin/profiles", 200, { name: "Shared" }, cookie)).body;
    const path = `/api/admin/profiles/${shared.id}`;
    const grant = {
      account: viewer.id,
      watch: true,
      settings: false,
      sources: false,
      revision: shared.revision,
    };
    await call(`${path}/access`, 200, grant, cookie, "PUT");
    await call(`${path}/access`, 409, grant, cookie, "PUT");
    const sharedUnlock = `/api/profiles/${shared.id}/unlock`;
    assert.equal((await call(sharedUnlock, 200, {}, viewerCookie)).body.canEdit, false);
    await call("/api/playlist", 403, "https://test.invalid", viewerCookie, "POST", {
      "content-type": "text/plain",
    });
    await call("/api/channel-groups", 403, { name: "Forbidden" }, viewerCookie);
    const viewerWs = await socket(viewerCookie);
    const viewerClosed = once(viewerWs, "close", { signal: AbortSignal.timeout(5000) });
    const viewerSnapshot = (await call("/api/sync/snapshot", 200, undefined, viewerCookie)).body;
    const lockedEdit = { id: crypto.randomUUID(), name: "language", base: 0, value: "fr" };
    assert.equal(
      (
        await call(
          "/api/sync/push",
          200,
          { epoch: viewerSnapshot.epoch, edits: [lockedEdit] },
          viewerCookie,
        )
      ).body.results[0].status,
      "locked",
    );
    await call(`${path}/access`, 200, { ...grant, watch: false, revision: 2 }, cookie, "PUT");
    assert.equal((await call("/api/me", 200, undefined, viewerCookie)).body.profileId, null);
    await viewerClosed;
    await call(sharedUnlock, 403, {}, viewerCookie);
    await call(path, 200, { name: "Shared", revision: 3, pin: "9876" }, cookie, "PUT");
    await call(`${path}?revision=3`, 409, undefined, cookie, "DELETE");
    await call(`${path}?revision=4`, 200, undefined, cookie, "DELETE");
    await call(account, 200, { disabled: true }, cookie, "PUT");
    await call("/api/me", 401, undefined, viewerCookie);
    await call(account, 200, { disabled: false }, cookie, "PUT");
    member.password = token();
    await call(
      `${account}/password`,
      204,
      { adminPassword: owner.password, newPassword: member.password },
      cookie,
      "PUT",
    );
    await call("/api/login", 200, member);
    const device = (await call(`${account}/devices`, 200, undefined, cookie)).body[0];
    await call(`${account}/devices/${device.id}`, 204, undefined, cookie, "DELETE");
    await call(`/api/users/${user.id}`, 403, undefined, cookie, "DELETE");
    const extra = await call("/api/users", 201, { username: "extra", password: token() }, cookie);
    await call(`/api/users/${extra.body.id}`, 200, undefined, cookie, "DELETE");
    const upload = (path: string, data: string, status = 200) =>
      call(path, status, data, cookie, "POST", { "content-type": "text/plain; charset=utf-8" });
    const browse = async (path: string) => (await call(path, 200, undefined, cookie)).body;
    const shows =
      '#EXTINF:50 series-id="s1" season="1" episode="1",Pilot\nhttps://test.invalid/series/1\n#EXTINF:60 series-id="s1" season="1" episode="2",Finale\nhttps://test.invalid/series/2';
    const movieUrl = "https://test.invalid/movie/private_token/1.mp4";
    const channels = Array.from(
      { length: 56 },
      (_, i) =>
        `#EXTINF:-1 tvg-logo="https://img.invalid/logo.png" tvg-id="network-${i}" group-title="News, Local",News ${i}\nhttps://test.invalid/live/${i}`,
    ).join("\n");
    const content = [
      "#EXTM3U",
      channels,
      shows,
      '#EXTINF:90.1 tvg-id="tt1234567",Film',
      movieUrl,
      "ftp://test.invalid/a",
    ].join("\n");
    await upload("/api/playlist", "#EXT-X-VERSION:3", 422);
    await upload("/api/playlist", "!".repeat(16385), 422);
    await upload("/api/playlist", "nuvora-portal:bad", 422);
    assert.deepEqual((await upload("/api/playlist", content)).body, { processed: 59, skipped: 1 });
    const live = await browse("/api/library?kind=live");
    assert.equal(live.items.length, 50);
    assert.equal(live.items[0].playlistName, "Imported files");
    assert.equal((await browse(`/api/library?kind=live&after=${live.next}`)).items.length, 6);
    assert.equal((await browse("/api/library?q=News")).items.length, 50);
    const versions = (await browse("/api/library/versions?after=0&word=Film")).items;
    assert.equal(versions.length, 1);
    const playlist = versions[0].playlist;
    const grid = await browse(`/api/guide?ordered=true&totals=true&start=100&playlist=${playlist}`);
    assert.equal(grid.total, 56);
    assert.equal(grid.items.length, 12);
    assert.equal(
      (await browse(`/api/guide?ordered=true&start=100&after=${grid.next}`)).previous,
      0,
    );
    assert.equal((await browse("/api/guide/number?number=3")).items.length, 0);
    assert.equal(
      (await browse(`/api/guide/channel?media=${grid.items[0].id}&start=100`)).items.length,
      1,
    );
    const episode = (await browse("/api/library?kind=episode")).items[0];
    assert.equal(
      (await browse(`/api/media/${episode.id}/episodes?playlist=${playlist}&after=100001`)).items[0]
        .title,
      "Finale",
    );
    const film = (await browse("/api/library?kind=vod")).items[0];
    assert.ok(!JSON.stringify(film).includes("private_token"));
    const encrypted = (await db.query("SELECT address FROM media WHERE id=$1", [film.id])).rows[0]
      .address;
    assert.equal(vault(process.env.NUVORA_MEDIA_KEY ?? "").open(encrypted), movieUrl);
    const media = `/api/media/${film.id}`;
    assert.deepEqual(await browse(media), { revision: 0, seconds: 0 });
    await call(`${media}/favorite`, 200, { favorite: true }, cookie, "PUT");
    const pos = { revision: 0, seconds: 12.5 };
    await call(`${media}/progress`, 200, pos, cookie, "PUT");
    await call(`${media}/progress`, 409, pos, cookie, "PUT");
    await call(`${media}/progress`, 400, { ...pos, watched: true }, cookie, "PUT");
    await upload("/api/playlist", content);
    const home = await browse("/api/home");
    assert.equal(home.favorites[0].movieId, "tt1234567");
    assert.equal(home.continueWatching[0].seconds, 12.5);
    await call(`${media}/progress`, 200, { revision: 1, seconds: 0, watched: true }, cookie, "PUT");
    assert.equal((await browse("/api/home")).continueWatching.length, 0);
    await upload("/api/portal-uploads", channels, 422);
    const portal = (
      await upload(
        "/api/portal-uploads",
        `#EXTINF:-1 tvg-id="a" group-title="B",Station\nnuvora-portal:${"a".repeat(32)}:123`,
      )
    ).body;
    assert.equal(portal.processed, 1);
    const staged = (await upload("/api/playlist-uploads?parts=4", content)).body;
    assert.equal(staged.processed, 2);
    if (!reference) {
      const { rows } = await db.query(
        "SELECT body FROM upload_frames WHERE upload=$1 ORDER BY frame",
        [staged.upload],
      );
      const crypt = vault(process.env.NUVORA_MEDIA_KEY ?? "");
      const entries = rows.flatMap(({ body }) => {
        assert.ok(!body.includes("https://"));
        return crypt
          .open(body.toString("base64"))
          .trim()
          .split("\n")
          .map((line) => JSON.parse(line));
      });
      assert.deepEqual(
        entries.map((e) => e.kind),
        ["episode", "episode"],
      );
    } else
      assert.equal(
        (
          await db.query("SELECT count(*)::int n FROM playlist_stage WHERE upload=$1", [
            staged.upload,
          ])
        ).rows[0].n,
        2,
      );
    const batch = Array.from(
      { length: 251 },
      (_, i) => `https://test.invalid/live/interrupted/${i}`,
    ).join("\n");
    await upload("/api/playlist", `${batch}\n#EXT-X-VERSION:3`, 422);
    assert.equal((await db.query("SELECT count(*)::int n FROM media")).rows[0].n, 309);
    const namedData =
      '#EXTINF:-1 group-title="Family",Family News\nhttps://test.invalid/live/family\n#EXTINF:-1 group-title="Shows" tvg-logo="https://example.invalid/poster",Series\nnuvora-show:123';
    const named = {
      name: "Family",
      upload: (await upload("/api/playlist-uploads", namedData)).body.upload,
    };
    const created = (await call("/api/playlists", 200, named, cookie)).body;
    await call("/api/playlists", 409, named, cookie);
    const itemPath = `/api/playlists/${created.id}`;
    const listing = `/api/library?kind=live&playlist=${created.id}`;
    assert.equal((await browse(listing)).items[0].title, "Family News");
    assert.equal((await browse("/api/playlists"))[0].entries, 2);
    assert.equal((await browse("/api/profile-playlists")).length, 0);
    assert.equal((await browse("/api/guide/playlists")).items.length, 2);
    assert.equal(
      (await browse(`${itemPath}/shows?kind=episode`)).items[0].poster,
      "https://example.invalid/poster",
    );
    const order = { expected: [created.id, playlist], order: [playlist, created.id] };
    await call("/api/playlists/order", 200, order, cookie, "PUT");
    await call("/api/playlists/order", 409, order, cookie, "PUT");
    assert.equal((await browse("/api/playlists?picker=1"))[0].id, playlist);
    const groups = await browse(`${itemPath}/groups?kind=live`);
    assert.equal(groups.all, true);
    const selection = {
      revision: groups.revision,
      kind: "live",
      enabled: false,
      code: groups.items[0].code,
    };
    await call(`${itemPath}/groups`, 200, selection, cookie, "PUT");
    assert.equal((await browse(listing)).items.length, 0);
    await call(`${itemPath}/groups`, 409, selection, cookie, "PUT");
    await call(
      `${itemPath}/groups`,
      200,
      { kind: "live", enabled: true, revision: 2 },
      cookie,
      "PUT",
    );
    await call(
      `${itemPath}/group-order`,
      409,
      { revision: 3, direction: "reset", kind: "live", category: "" },
      cookie,
      "PUT",
    );
    await call(itemPath, 409, { revision: 3, upload: named.upload }, cookie, "PUT");
    assert.equal((await browse(listing)).items[0].title, "Family News");
    await call(itemPath, 200, { revision: 3, upload: staged.upload, append: true }, cookie, "PUT");
    assert.equal((await browse(`/api/library?playlist=${created.id}`)).items.length, 3);
    const refreshStage = (await upload("/api/playlist-uploads", content)).body;
    const changed = (
      await call(itemPath, 200, { revision: 3, upload: refreshStage.upload }, cookie, "PUT")
    ).body;
    assert.notEqual(changed.handle, created.handle);
    await call(itemPath, 200, { revision: 4, name: "Archived", enabled: false }, cookie, "PUT");
    assert.equal((await browse(listing)).items.length, 0);
    await call(itemPath, 200, { revision: 5 }, cookie, "DELETE");
    assert.deepEqual(await browse(media), { revision: 2, seconds: 0 });
    const [ch, other] = live.items;
    const channel = `/api/media/${ch.id}`;
    const label = { revision: 0, name: " Local ", number: 37, playlist };
    assert.equal((await browse(`${channel}/channel`)).original, ch.title);
    await call(`${channel}/channel`, 204, label, cookie, "PUT");
    await call(`${channel}/channel`, 409, label, cookie, "PUT");
    await call(`/api/media/${other.id}/channel`, 409, label, cookie, "PUT");
    assert.equal((await browse("/api/guide/number?number=37")).items[0].title, "37 · Local");
    const logo = "https://img.invalid/logo.png";
    assert.equal((await browse(`${channel}/logo`)).provider, logo);
    const logoQuery = { ids: [ch.id], playlist };
    assert.equal(
      (await call("/api/media-artwork", 200, logoQuery, cookie)).body.items[0].url,
      logo,
    );
    const pixels = "/".repeat(32768);
    await call(`${channel}/logo`, 204, { revision: 0, pixels }, cookie, "PUT");
    await call(`${channel}/logo`, 409, { revision: 0, pixels: null }, cookie, "PUT");
    assert.equal(
      (await call("/api/channel-logos", 200, logoQuery, cookie)).body.items[0].pixels,
      pixels,
    );
    const move = {
      source: { id: ch.id, position: ch.channelPosition },
      target: { id: other.id, position: other.channelPosition },
      playlist,
    };
    await call("/api/guide/order", 204, move, cookie, "PUT");
    await call("/api/guide/order", 409, move, cookie, "PUT");
    assert.equal((await browse("/api/library?kind=live")).items[0].id, other.id);
    const hidden = "/api/guide/hidden";
    await call(hidden, 204, { media: ch.id }, cookie);
    assert.equal((await browse("/api/guide/number?number=37")).items.length, 0);
    const entry = (await browse(hidden)).items[0];
    assert.equal(entry.name, "37 · Local");
    await call(`${hidden}/${entry.id}`, 204, undefined, cookie, "DELETE");
    await call(`${hidden}/${entry.id}`, 404, undefined, cookie, "DELETE");
    const custom = "/api/channel-groups";
    const gid = (await call(custom, 200, { name: " Sports ", media: ch.id }, cookie)).body.id;
    const groupPath = `${custom}/${gid}`;
    assert.equal((await browse(`${custom}?media=${ch.id}`)).groups[0].member, true);
    assert.equal((await browse(`/api/guide?start=1&customGroup=${gid}`)).items[0].id, ch.id);
    await call(groupPath, 204, { revision: 1, name: "Weekend" }, cookie, "PUT");
    await call(`${groupPath}/members/${ch.id}`, 204, { revision: 2, member: false }, cookie, "PUT");
    await call(groupPath, 409, { revision: 2 }, cookie, "DELETE");
    await call(groupPath, 204, { revision: 3 }, cookie, "DELETE");
    const guidePath = `/api/playlists/${playlist}/guide`;
    const target = `${guidePath}/${ch.id}`;
    const revision = (await browse(target)).revision;
    const guideUpload = (data: string, status: number, rev = revision) =>
      call(`${guidePath}?revision=${rev}`, status, data, cookie, "PUT", {
        "content-type": "text/plain",
      });
    const station = {
      channel: "network-0",
      title: "Morning Report",
      description: "Daily news",
      start: 1000,
      stop: 2200,
      artwork: "https://img.invalid/news",
    };
    const schedule = `${Array.from({ length: 56 }, (_, i) => JSON.stringify({ ...station, channel: `network-${i}` })).join("\n")}\n`;
    await guideUpload(schedule, 422);
    await guideUpload(`${schedule}{"end":55}\n`, 422);
    assert.deepEqual((await guideUpload(`${schedule}{"end":56}\n`, 200)).body, {
      processed: 56,
      skipped: 0,
    });
    await guideUpload(schedule, 409);
    const unmatched = `${JSON.stringify({ ...station, channel: "elsewhere" })}\n{"end":1}\n`;
    await guideUpload(unmatched, 422, revision + 1);
    assert.equal(
      (await browse("/api/guide?ordered=true&start=1100")).items[0].guide[0].title,
      station.title,
    );
    assert.equal(
      (await browse(`/api/guide/artwork?media=${ch.id}&start=1000`)).url,
      station.artwork,
    );
    assert.ok((await browse("/api/guide/groups")).groups.includes("News, Local"));
    assert.deepEqual((await browse("/api/guide/groups?favorites=true")).groups, []);
    assert.equal((await browse("/api/guide/channels?q=Local")).items[0].id, ch.id);
    const firstPage = await browse("/api/guide/search?q=Mor");
    assert.equal(firstPage.more, true);
    assert.equal(
      (
        await browse(
          `/api/guide/search?q=Mor&afterStart=1000&afterChannel=${firstPage.items[49].id}`,
        )
      ).items.length,
      6,
    );
    assert.equal((await browse("/api/guide/search?q=Morning%20R")).items.length, 50);
    const config = { revision: revision + 1, minutes: 30, channel: "network-1" };
    await call(target, 200, config, cookie, "PUT");
    await call(target, 409, config, cookie, "PUT");
    assert.equal((await browse(target)).minutes, 30);
    assert.equal(
      (await browse(`/api/guide/artwork?media=${ch.id}&start=2800`)).url,
      station.artwork,
    );
    const startSlot = async (path: string, body: unknown = {}) =>
      (await call(path, 201, body, cookie)).body;
    const slotPath = (slot: { playbackId: number }) => `/api/playback/${slot.playbackId}`;
    const stopSlot = (slot: { playbackId: number }) =>
      call(slotPath(slot), 204, undefined, cookie, "DELETE");
    assert.equal((await browse("/api/addons")).personal, true);
    const origin = "https://test.invalid";
    await call("/api/media-server/playback", 400, { origin: `${origin}/private` }, cookie);
    await stopSlot(await startSlot("/api/media-server/playback", { origin }));
    await stopSlot(await startSlot("/api/addons/playback", { origin, addons: [origin] }));
    const local = await startSlot("/api/folders/playback");
    await db.query("UPDATE playbacks SET expires=now()-interval '1 second' WHERE id=$1", [
      local.playbackId,
    ]);
    await call(slotPath(local), 404, undefined, cookie, "PUT");
    assert.equal((await browse(`${channel}/capture`)).allowed, true);
    await call(`${media}/capture`, 403, {}, cookie);
    const liveSlot = await startSlot(`${channel}/playback`);
    assert.equal(liveSlot.url, `${origin}/live/0`);
    assert.equal(liveSlot.recordable, true);
    assert.ok(liveSlot.liveHandle);
    await call(`${slotPath(liveSlot)}/started`, 204, {}, cookie);
    assert.equal((await browse("/api/library?kind=liveHistory")).items[0].id, ch.id);
    await call("/api/live-history", 204, undefined, cookie, "DELETE");
    await call(`${slotPath(liveSlot)}/started`, 204, {}, cookie);
    assert.equal((await browse("/api/home")).liveHistory.length, 0);
    await call(slotPath(liveSlot), 204, undefined, cookie, "PUT");
    await stopSlot(liveSlot);
    await call(slotPath(liveSlot), 404, undefined, cookie, "PUT");
    await stopSlot(await startSlot(`${channel}/capture`));
    const recording = await startSlot(`${channel}/recording-playback`);
    assert.deepEqual(Object.keys(recording), ["playbackId"]);
    await stopSlot(recording);
    await call(
      `${channel}/replay`,
      404,
      { title: station.title, start: 2800, stop: 4000, playlist },
      cookie,
    );
    const episodePath = `/api/media/${episode.id}/episode-playback`;
    await call(episodePath, 412, { title: "Changed", playlist }, cookie);
    const episodeSlot = await startSlot(episodePath, { title: "Pilot", playlist });
    assert.equal(episodeSlot.navigation.next.title, "Finale");
    await stopSlot(episodeSlot);
    await upload(
      "/api/playlist",
      '#EXTINF:-1 nuvora-connections="1",Limited\nhttps://limited.invalid/live/stream',
    );
    const limitedId = (await browse("/api/library?q=Limited")).items[0].id;
    const limitedPath = `/api/media/${limitedId}/playback`;
    const races = await Promise.all(
      [0, 1].map(() =>
        fetch(first.base + limitedPath, { method: "POST", headers: { cookie, "x-nuvora": "1" } }),
      ),
    );
    assert.deepEqual(races.map((r) => r.status).sort(), [201, 409]);
    const winner = await races.find((r) => r.status === 201)?.json();
    await call(`${slotPath(winner)}/pause`, 204, {}, cookie);
    const competingSlot = await startSlot(limitedPath);
    await call(`${slotPath(winner)}/resume`, 409, {}, cookie);
    await stopSlot(competingSlot);
    await call(`${slotPath(winner)}/resume`, 204, {}, cookie);
    await stopSlot(winner);
    const snap = await browse("/api/sync/snapshot");
    assert.equal(snap.syncVersion, reference ? 5 : 9);
    await call("/api/sync/changes", 409, undefined, cookie);
    const ws = await socket(cookie);
    const signal = once(ws, "message", { signal: AbortSignal.timeout(5000) });
    const edit = (name: string, value: unknown, base = 0) => ({
      id: crypto.randomUUID(),
      name,
      base,
      value,
    });
    const epoch = snap.epoch;
    const legacy = { epoch, edits: [edit("language", "en"), edit(`favorite:${film.id}`, false)] };
    const pushed = (await call("/api/sync/push", 200, legacy, cookie)).body;
    assert.equal(String((await signal)[0]), "sync");
    ws.close();
    assert.equal(pushed.results[0].status, "ok");
    assert.deepEqual((await call("/api/sync/push", 200, legacy, cookie)).body, pushed);
    const delta = await browse(`/api/sync/changes?epoch=${epoch}&after=${snap.cursor}`);
    assert.equal(delta.records[0].value, "en");
    const writer = crypto.randomUUID();
    const batchV5 = {
      epoch,
      writer,
      sequence: 1,
      edits: [
        edit("sourceMaxGB", 1.25),
        edit("channelFormats", { "3": "HLS", "1": "DASH" }),
        edit("vault", "A".repeat(64)),
      ],
    };
    const saved = (await call("/api/sync/push", 200, batchV5, cookie)).body;
    assert.ok(saved.results.every((r: { status: string }) => r.status === "ok"));
    assert.equal(
      (await db.query("SELECT fingerprint FROM sync_writers WHERE writer=$1", [writer])).rows[0]
        .fingerprint,
      digest(JSON.stringify(batchV5.edits)),
    );
    retry = batchV5;
    receipt = saved;
    await call("/api/sync/push", 409, { ...batchV5, sequence: 3 }, cookie);
    await call("/api/sync/push", 409, { ...batchV5, edits: legacy.edits }, cookie);
    await call(
      "/api/sync/push",
      422,
      { ...batchV5, sequence: 2, edits: [edit("sourceOrder", ["SERVER:", "SERVER:"])] },
      cookie,
    );
    await call(
      "/api/sync/push",
      400,
      { epoch, edits: [edit("providers", [{ password: "unsafe" }])] },
      cookie,
    );
    assert.equal(
      (await call("/api/sync/push", 200, { epoch, edits: [edit("vault", null)] }, cookie)).body
        .results[0].status,
      "stale",
    );
    const claim = { playlist, kind: "guide", action: "claim", hours: 6 };
    const lease = async (action = "claim") =>
      (await call("/api/sync/lease", 200, { ...claim, action }, cookie)).body;
    assert.equal((await lease()).granted, true);
    assert.equal((await lease()).granted, false);
    await lease("done");
    assert.equal((await lease()).granted, false);
    assert.ok((await browse("/api/sync/devices")).some((s: { synced: string }) => s.synced));
    const adminSync = `${account}/sync`;
    await call(adminSync, 400, { name: "theme", value: "dark" }, cookie, "PUT");
    await call(adminSync, 200, { name: "small", value: true }, cookie, "PUT");
    assert.equal((await browse(adminSync)).locks.small, true);
    const profileAdmin = `/api/admin/profiles/${user.id}`;
    const options = await browse(`${profileAdmin}/options?q=Limited`);
    assert.equal(options.channels[0].id, limitedId);
    assert.equal(options.playlists[0].ref.length, 64);
    const preference = { mode: "value", profile: user.id, name: "audio", value: "fr" };
    await call("/api/admin/settings", 200, preference, cookie, "PUT");
    await call("/api/admin/settings", 400, { ...preference, name: "vault" }, cookie, "PUT");
    assert.equal((await browse(`${profileAdmin}/settings`)).values.audio, "fr");
    const settingsPath = "/api/settings-templates";
    const configuration = {
      action: "save",
      name: "Living room",
      settings: { audio: "en", small: true },
    };
    const savedTemplate = (await call(settingsPath, 200, configuration, cookie)).body;
    const version = { id: savedTemplate.id, revision: savedTemplate.revision };
    assert.equal((await browse(settingsPath))[0].name, configuration.name);
    const selectedProfiles = { ...version, members: [user.id], whole: true };
    await call(settingsPath, 200, { ...selectedProfiles, action: "lock" }, cookie);
    const preferences = (await browse("/api/sync/snapshot")).locks;
    assert.equal(preferences.audio, "en");
    assert.equal(preferences.subtitles, null);
    await call(settingsPath, 200, { ...selectedProfiles, action: "release" }, cookie);
    await call(settingsPath, 200, { ...selectedProfiles, action: "preference" }, cookie);
    assert.equal((await browse(`${settingsPath}/member/${user.id}`)).audio, "en");
    await call(settingsPath, 200, { ...selectedProfiles, action: "reset" }, cookie);
    await call(settingsPath, 200, { ...version, action: "default", group: null }, cookie);
    assert.equal((await browse("/api/sync/snapshot")).defaults.small, true);
    await call(settingsPath, 200, { ...version, action: "inherit", group: null }, cookie);
    await call(settingsPath, 200, { ...configuration, version }, cookie);
    await call(settingsPath, 409, { ...version, action: "delete" }, cookie);
    await call(settingsPath, 200, { ...version, action: "delete", revision: 2 }, cookie);
    const services = "/api/admin/connections";
    const personal = "/api/connections";
    const makeSelection = (scope: string, until: number, device = token().slice(0, 32)) =>
      vault(process.env.NUVORA_MEDIA_KEY ?? "").seal(
        JSON.stringify({
          purpose: "plex-server",
          scope,
          until,
          endpoint: { url: "https://plex.invalid", key: token(), device },
        }),
      );
    const scope = `${digest(/(?:^|; )nuvora=([^;]+)/.exec(cookie)?.[1] ?? "")}/true/${user.id}`;
    const plexConfig = {
      kind: "plex",
      label: "Plex",
      hours: 0,
      profiles: [],
      plexSelection: makeSelection(scope, Date.now() + 60000),
    };
    await call(`${services}/plex/servers`, 409, { ticket: plexConfig.plexSelection }, cookie);
    await call(`${personal}/plex/servers`, 409, { ticket: "wrong" }, cookie);
    await call(services, 409, { ...plexConfig, plexSelection: makeSelection(scope, 1) }, cookie);
    await call(
      services,
      409,
      { ...plexConfig, plexSelection: makeSelection(scope, Date.now() + 60000, "bad") },
      cookie,
    );
    await call(personal, 409, plexConfig, cookie);
    const linked = (await call(services, 200, plexConfig, cookie)).body;
    await call(`${services}/${linked.id}?revision=1`, 200, undefined, cookie, "DELETE");
    const endpoint = { url: `https://media.invalid/feed?auth=${token()}` };
    const inputService = {
      kind: "m3u",
      label: "Managed",
      mode: "direct",
      endpoint,
      profiles: [user.id],
      capacity: 1,
      hours: 0,
    };
    await call(services, 400, inputService, cookie);
    await call(personal, 403, inputService, cookie);
    const configured = { ...inputService, expose: true };
    const service = (await call(services, 200, configured, cookie)).body;
    const servicePath = `${personal}/${service.id}`;
    const adminService = `${services}/${service.id}`;
    const versionOnly = { revision: service.revision };
    for (const response of [
      await browse(services),
      await browse(personal),
      await browse("/api/admin/setting-sources"),
    ]) {
      assert.ok(!JSON.stringify(response).includes("media.invalid"));
    }
    await call(`${adminService}/reveal`, 403, { password: "wrong" }, cookie);
    assert.deepEqual(
      (await call(`${adminService}/reveal`, 200, { password: owner.password }, cookie)).body,
      endpoint,
    );
    const layout = { hidden: ["a".repeat(64)] };
    await call(`${servicePath}/direct-layout`, 200, { ...versionOnly, layout }, cookie, "PUT");
    const exposed = (await call(`${servicePath}/direct`, 200, {}, cookie)).body;
    assert.equal(exposed.url, endpoint.url);
    assert.deepEqual(exposed.layout, layout);
    const activityPath = `${servicePath}/direct-activity`;
    const progressEdit = {
      ...versionOnly,
      ref: "a".repeat(64),
      position: 0,
      seconds: 12,
      completed: false,
    };
    await call(activityPath, 200, progressEdit, cookie, "PUT");
    await call(activityPath, 409, progressEdit, cookie, "PUT");
    assert.equal((await call(activityPath, 200, versionOnly, cookie)).body.items[0].seconds, 12);
    const directPlayer = await startSlot(`${servicePath}/direct-playback`, versionOnly);
    await call(`${servicePath}/direct-playback`, 409, versionOnly, cookie);
    await call(`${servicePath}/enabled`, 200, { enabled: false }, cookie, "PUT");
    await call(`${servicePath}/direct`, 404, {}, cookie);
    await call(slotPath(directPlayer), 404, undefined, cookie, "PUT");
    await call(
      adminService,
      200,
      { ...configured, ...versionOnly, mode: "full", expose: false },
      cookie,
      "PUT",
    );
    await call(adminService, 409, { ...configured, ...versionOnly }, cookie, "PUT");
    await call(`${adminService}?revision=2`, 200, undefined, cookie, "DELETE");
    const addon = {
      kind: "addon",
      label: "Sample",
      endpoint: { url: "https://catalog.invalid/manifest.json" },
    };
    const personalAddon = (await call(personal, 200, addon, cookie)).body;
    const personalPath = `${personal}/${personalAddon.id}`;
    await call(
      `${personalPath}/addon-hidden`,
      200,
      { revision: 1, hidden: ["movie"] },
      cookie,
      "PUT",
    );
    await call(personalPath, 200, { ...addon, label: "Renamed", revision: 1 }, cookie, "PUT");
    await call(`${personalPath}?revision=2`, 200, undefined, cookie, "DELETE");
    previous = cookie;
  } finally {
    await first.stop();
  }
  const second = await start();
  try {
    const call = client(second.base);
    await call("/api/me", 200, undefined, previous);
    assert.deepEqual((await call("/api/sync/push", 200, retry, previous)).body, receipt);
    await call("/api/logout", 204, {}, previous);
    await call("/api/me", 401, undefined, previous);
  } finally {
    await second.stop();
  }
  const password = token();
  const recovery = launch("recover-owner", owner.username);
  recovery.stdin.end(`${password}\n${password}\n`);
  assert.equal((await once(recovery, "exit"))[0], 0);
  assert.ok(
    await matches(
      password,
      (await db.query("SELECT password FROM accounts WHERE admin")).rows[0].password,
    ),
  );
  const transfer = launch("transfer-owner", owner.username, member.username);
  const newPassword = token();
  transfer.stdin.end([password, newPassword, newPassword, ""].join("\n"));
  assert.equal((await once(transfer, "exit"))[0], 0);
  assert.equal(
    (await db.query("SELECT username FROM accounts WHERE admin")).rows[0].username,
    member.username,
  );
  assert.equal((await db.query("SELECT count(*)::int AS n FROM sessions")).rows[0].n, 0);
  const future = (reference ? migrations : postgresMigrations).length + 1;
  await db.query("INSERT INTO migrations VALUES($1)", [future]);
  assert.notEqual((await once(launch(), "exit"))[0], 0);
  await db.query("DELETE FROM migrations WHERE version=50");
  assert.notEqual((await once(launch(), "exit"))[0], 0);
  assert.equal((await db.query("SELECT max(version) AS n FROM migrations")).rows[0].n, future);
  console.log("PostgreSQL and HTTP compatibility scenarios passed");
} finally {
  await db.end();
}
