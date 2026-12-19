import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";
import { connect } from "../packages/database/index.ts";
import { migrations } from "../packages/database/schema.ts";
import { dash, hls } from "../packages/providers/manifests.ts";
import { permittedAddress } from "../packages/providers/transport.ts";
import { createApp } from "../server/app.ts";
import { token } from "../server/security.ts";

test("profiles separate authentication, shared libraries, permissions and administrator policies", async (t) => {
  const db = await connect();
  const app = await createApp(db, { key: token(), origin: "https://nuvora.test" });
  t.after(() => app.close());
  async function call(
    cookie: string,
    path: string,
    body?: object | string,
    status = 200,
    method: "POST" | "PUT" | "GET" | "DELETE" = body === undefined ? "GET" : "POST",
  ) {
    const res = await app.inject({
      url: "/api/" + path,
      method,
      headers: {
        "x-nuvora": "1",
        cookie,
        ...(typeof body === "string" ? { "content-type": "text/plain" } : {}),
      },
      payload: body,
    });
    assert.equal(res.statusCode, status, path + " " + res.body.slice(0, 100));
    return path === "login" ? "nuvora=" + res.cookies[0]?.value : res.body ? res.json() : null;
  }
  const credentials = { username: "admin", password: token() };
  await call("", "setup", credentials, 201);
  const admin = await call("", "login", credentials);
  const users = [];
  for (const username of ["alice", "bob"]) {
    const data = { username, password: token() };
    users.push({
      id: (await call(admin, "users", data, 201)).id,
      cookie: await call("", "login", data),
    });
  }
  const alice = users[0]!,
    bob = users[1]!;
  assert.equal((await call(alice.cookie, "me")).canRecord, false);
  assert.equal((await call(admin, "me")).canRecord, true);
  const profile = await call(admin, "admin/profiles", { name: "Kids", pin: "5681" });
  const id = profile.id;
  const grant = (account: number, revision: number, settings: boolean, watch = true) =>
    call(
      admin,
      "admin/profiles/" + id + "/access",
      { revision, account, settings, sources: settings, watch, record: account === alice.id },
      200,
      "PUT",
    );
  const unlock = (cookie: string, pin: string, status = 200) =>
    call(cookie, "profiles/" + id + "/unlock", { pin }, status);
  await grant(alice.id, 1, true);
  await grant(bob.id, 2, false);
  assert.equal((await call(admin, "audit"))[0].target, "bob · Profile Kids");
  await unlock(admin, "5681", 403);
  await unlock(alice.cookie, "1111", 403);
  await unlock(alice.cookie, "5681");
  await unlock(bob.cookie, "5681");
  assert.equal((await call(alice.cookie, "me")).profileId, id);
  assert.equal((await call(alice.cookie, "me")).canRecord, true);
  assert.equal((await call(bob.cookie, "me")).canRecord, false);
  await call(alice.cookie, "users/" + alice.id, { disabled: false }, 403, "PUT");
  await call(admin, "users/" + alice.id, { disabled: false }, 200, "PUT");
  const data = '#EXTINF:-1 nuvora-record="true",News\nhttps://rec.invalid/live/a.m3u8';
  const upload = (await call(alice.cookie, "playlist-uploads", data)).upload;
  const list = (await call(alice.cookie, "playlists", { name: "Recorder", upload })).id;
  const channel = (await call(alice.cookie, "library?playlist=" + list)).items[0];
  const capture = "media/" + channel.id + "/capture";
  assert.equal((await call(alice.cookie, capture)).allowed, true);
  assert.equal((await call(bob.cookie, capture)).allowed, false);
  await call(bob.cookie, capture, {}, 403);
  await call(alice.cookie, "playlists/" + list, { revision: 1 }, 200, "DELETE");
  await call(alice.cookie, "profiles/" + alice.id + "/unlock", {});
  assert.equal((await call(alice.cookie, "me")).canRecord, false);
  await unlock(alice.cookie, "5681");
  await call(bob.cookie, "playlist", "https://example.test/1.ts", 403);
  await call(alice.cookie, "playlist", "#EXTINF:120,My film\nhttps://example.test/movie/a.mp4");
  assert.ok(
    (await call(bob.cookie, "library")).items.some(
      (item: { title: string }) => item.title === "My film",
    ),
  );
  assert.equal((await call(admin, "library")).items.length, 0);
  const { epoch } = await call(bob.cookie, "sync/snapshot");
  const set = (cookie: string, value: string) =>
    call(cookie, "sync/push", {
      epoch,
      edits: [{ name: "decoder", value, base: 0, id: randomUUID() }],
    });
  assert.equal((await set(bob.cookie, "AUTO")).results[0].status, "locked");
  assert.equal((await set(alice.cookie, "HARDWARE")).results[0].status, "ok");
  await call(
    admin,
    "admin/settings",
    { mode: "lock", profile: id, name: "decoder", value: "SOFTWARE" },
    200,
    "PUT",
  );
  await call(admin, "admin/settings", { mode: "lock", name: "decoder", value: "AUTO" }, 200, "PUT");
  assert.equal((await call(bob.cookie, "sync/snapshot")).locks.decoder, "AUTO");
  assert.equal((await set(alice.cookie, "HARDWARE")).results[0].status, "locked");
  await call(admin, "admin/settings", { mode: "lock", name: "decoder", value: null }, 200, "PUT");
  assert.equal((await call(bob.cookie, "sync/snapshot")).locks.decoder, "SOFTWARE");
  await call(bob.cookie, "admin/profiles", undefined, 403);
  const secret = token();
  const config = {
    kind: "m3u",
    label: "News",
    profiles: [id],
    endpoint: { url: "https://fixture.invalid/list?secret=" + secret },
  };
  await call(admin, "admin/connections", { ...config, mode: "direct" }, 400);
  const service = await call(admin, "admin/connections", config);
  const history = await call(admin, "audit");
  assert.equal(history[0].target, "Connection #" + service.id);
  assert.ok(!JSON.stringify(history).includes(secret));
  await call(alice.cookie, "connections/" + service.id + "/direct", {}, 404);
  const direct = await call(admin, "admin/connections", {
    label: "Direct server",
    kind: "jellyfin",
    endpoint: { url: "https://fixture.invalid", username: "test", key: secret, password: "unused" },
    mode: "direct",
    expose: true,
    profiles: [id],
    hours: 0,
    guideHours: 0,
    capacity: 1,
  });
  const path = "connections/" + direct.id + "/direct";
  await call(admin, path, {}, 404);
  const client = await call(alice.cookie, path, {});
  assert.equal(client.key, secret);
  assert.equal(client.password, undefined);
  await call(alice.cookie, path + "-playback", { revision: 2 }, 409);
  await call(alice.cookie, path + "-playback", { revision: 1 }, 201);
  await call(bob.cookie, path + "-playback", { revision: 1 }, 409);
  await call(admin, "admin/connections/" + direct.id + "?revision=1", undefined, 200, "DELETE");
  await call(alice.cookie, path, {}, 404);

  assert.ok(!JSON.stringify(await call(bob.cookie, "connections")).includes(secret));
  assert.ok(!JSON.stringify(await db.query("SELECT * FROM connections")).includes(secret));
  await call(
    bob.cookie,
    "admin/connections/" + service.id + "/reveal",
    { password: credentials.password },
    403,
  );
  assert.deepEqual(
    await call(admin, "admin/connections/" + service.id + "/reveal", {
      password: credentials.password,
    }),
    config.endpoint,
  );
  await call(alice.cookie, "connections", { ...config, profiles: [], lan: true }, 403);
  await grant(bob.id, 3, false, false);
  await call(bob.cookie, "library", undefined, 403);
  await unlock(bob.cookie, "5681", 403);
  await call(alice.cookie, "profiles/lock", {});
  await call(alice.cookie, "sync/snapshot", undefined, 403);
  await unlock(alice.cookie, "5681");
  const local = Object.values(networkInterfaces())
    .flat()
    .find(
      (x) =>
        x?.family === "IPv4" &&
        !x.internal &&
        permittedAddress(x.address, true) &&
        !permittedAddress(x.address, false),
    );
  await t.test(
    "LAN server refresh and relay with HLS, byte ranges, capacity and revocation",
    { skip: !local },
    async (t) => {
      if (!local) return;
      const server = createServer((req, res) => {
        if (req.url === "/stream/movie/tt1234567.json")
          res.end(
            JSON.stringify({
              streams: [{ name: "HD", url: "http://" + req.headers.host + "/private.m3u8" }],
            }),
          );
        else if (
          req.url === "/3/find/tt1234567?external_source=imdb_id" &&
          req.headers.authorization === "Bearer " + secret
        )
          res.end(
            JSON.stringify({ movie_results: [{ id: 14, overview: "A film" }], tv_results: [] }),
          );
        else if (req.url?.startsWith("/Items?") && req.headers["x-emby-token"] === secret)
          res.end(
            JSON.stringify({
              Items: [
                {
                  Id: "10",
                  SeriesId: "7",
                  SeriesName: "Fixture",
                  Name: "Pilot",
                  ParentIndexNumber: 1,
                  IndexNumber: 1,
                },
              ],
            }),
          );
        else if (
          req.url === "/Videos/10/stream?Static=true" &&
          req.headers["x-emby-token"] === secret
        )
          res.end("media");
        else if (req.url === "/list")
          res.end(
            '#EXTINF:-1 tvg-id="abc",Fixture\nhttp://' + req.headers.host + "/private.m3u8\n",
          );
        else if (req.url === "/guide")
          res.end(
            '<tv><programme channel="abc" start="20261220210000 +0000" stop="20261220220000 +0000"><title>Fixtures</title></programme></tv>',
          );
        else if (req.url === "/private.m3u8") res.end("#EXTM3U\n#EXTINF:5,\nsecret.ts\n");
        else if (req.url === "/secret.ts" && req.headers.range === "bytes=0-2") {
          res.writeHead(206, { "Content-Range": "bytes 0-2/10" });
          res.end("abc");
        } else {
          res.writeHead(404);
          res.end();
        }
      });
      server.listen(0, local.address);
      await once(server, "listening");
      t.after(() => server.close());
      const addr = server.address();
      assert.ok(addr && typeof addr !== "string");
      const root = "http://" + local.address + ":" + addr.port;
      const jelly = await call(admin, "admin/connections", {
        label: "Family media",
        kind: "jellyfin",
        lan: true,
        profiles: [id],
        endpoint: { url: root, key: secret, username: "viewer" },
      });
      await call(admin, "admin/connections/" + jelly.id + "/refresh", {});
      const episode = (await call(alice.cookie, "library?kind=episode")).items[0];
      assert.ok(episode.title.includes("Pilot"));
      const playback = await call(alice.cookie, "media/" + episode.id + "/playback", {}, 201);
      assert.ok(!JSON.stringify(playback).includes(secret));
      const resource = new URL(playback.url).pathname;
      assert.equal((await app.inject({ url: resource })).body, "media");
      await call(
        alice.cookie,
        "connections/" + jelly.id + "/enabled",
        { enabled: false },
        200,
        "PUT",
      );
      assert.equal((await app.inject({ url: resource })).statusCode, 404);
      assert.equal((await call(alice.cookie, "library?kind=episode")).items.length, 0);
      await call(
        alice.cookie,
        "connections/" + jelly.id + "/enabled",
        { enabled: true },
        200,
        "PUT",
      );
      assert.equal((await call(alice.cookie, "library?kind=episode")).items[0].id, episode.id);
      const addon = await call(admin, "admin/connections", {
        label: "Fixture addon",
        kind: "addon",
        profiles: [id],
        lan: true,
        endpoint: { url: root + "/manifest.json" },
      });
      await call(admin, "admin/connections", {
        label: "Metadata",
        kind: "metadata",
        profiles: [id],
        lan: true,
        endpoint: { url: root, key: secret },
      });
      assert.equal((await call(alice.cookie, "metadata/tt1234567")).movie.overview, "A film");
      const choices = await call(alice.cookie, "connections/" + addon.id + "/streams", {
        type: "movie",
        video: "tt1234567",
      });
      assert.equal(choices.items[0].label, "HD");
      assert.ok(!JSON.stringify(choices).includes("private"));
      const selected = { selection: choices.items[0].selection };
      await call(admin, "connections/playback", selected, 404);
      const addonPlay = await call(alice.cookie, "connections/playback", selected, 201);
      assert.equal((await app.inject({ url: new URL(addonPlay.url).pathname })).statusCode, 200);
      await call(admin, "admin/connections/" + addon.id + "?revision=1", undefined, 200, "DELETE");
      await call(alice.cookie, "connections/playback", selected, 404);
      const service = await call(admin, "admin/connections", {
        label: "Sport",
        kind: "m3u",
        profiles: [id, (await call(admin, "me")).id],
        lan: true,
        capacity: 1,
        endpoint: { url: root + "/list", guide: root + "/guide" },
      });
      await call(admin, "admin/connections/" + service.id + "/refresh", {});
      const channel = async (cookie: string) =>
        (await call(cookie, "library?kind=live")).items[0].id;
      const play = await call(
        alice.cookie,
        "media/" + (await channel(alice.cookie)) + "/playback",
        {},
        201,
      );
      assert.ok(!JSON.stringify(play).includes("private"));
      await call(admin, "media/" + (await channel(admin)) + "/playback", {}, 409);
      const manifest = await app.inject({ url: new URL(play.url).pathname });
      assert.equal(manifest.statusCode, 200);
      assert.ok(!manifest.body.includes("secret"));
      const segment = new URL(manifest.body.split("\n")[2] as string).pathname;
      const data = await app.inject({ url: segment, headers: { range: "bytes=0-2" } });
      assert.equal(data.statusCode, 206);
      assert.equal(data.body, "abc");
      await call(alice.cookie, "profiles/lock", {});
      assert.equal((await app.inject({ url: segment })).statusCode, 404);
      await call(
        admin,
        "admin/connections/" + service.id + "?revision=1",
        undefined,
        200,
        "DELETE",
      );
      assert.equal((await call(admin, "library?kind=live")).items.length, 0);
    },
  );
});
test("relay validates private networks and rewrites child manifests", () => {
  for (const address of ["127.0.0.1", "169.254.169.254", "::1", "::ffff:127.0.0.1"])
    assert.equal(permittedAddress(address, true), false);
  assert.equal(permittedAddress("10.0.0.10", false), false);
  assert.equal(permittedAddress("10.0.0.10", true), true);
  assert.equal(
    hls('#EXTM3U\n#EXT-X-MAP:URI="init.mp4"\nabc.ts', () => "/relay"),
    '#EXTM3U\n#EXT-X-MAP:URI="/relay"\n/relay',
  );
  const mpd = dash(
    '<MPD><Period><BaseURL>https://media.test/</BaseURL><SegmentTemplate media="p-$Number$.m4s" initialization="a.mp4"/></Period></MPD>',
    "https://fixture.test/a.mpd",
    (url) => (url.includes("Number") ? "/chunk/$Number$" : "/init"),
  );
  assert.ok(!mpd.includes("media.test"));
  assert.ok(mpd.includes("/chunk/$Number$"));
});

test("migration 36 keeps recording rights on existing grants without enabling new grants", async (t) => {
  const db = new PGlite();
  t.after(() => db.close());
  await db.exec(migrations.slice(0, 35).join("\n"));
  await db.exec(`
    INSERT INTO accounts(id,username,password,admin,can_record) VALUES
      (1,'owner','unused',true,false),(2,'allowed','unused',false,true),(3,'restricted','unused',false,false);
    INSERT INTO profiles(id,name) VALUES(1,'Family'),(2,'New');
    INSERT INTO profile_access SELECT id,1,true,true FROM accounts;
  `);
  await db.exec(migrations[35]!);
  await db.exec(
    "INSERT INTO profile_access(account,profile,settings,sources) VALUES(2,2,true,true)",
  );
  const rows = await db.query<{ can_record: boolean }>(
    "SELECT can_record FROM profile_access ORDER BY profile,account",
  );
  assert.deepEqual(
    rows.rows.map((row) => row.can_record),
    [true, true, false, false],
  );
});
