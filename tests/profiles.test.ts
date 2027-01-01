import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";
import { migrations } from "../packages/database/schema.ts";
import { dash, hls } from "../packages/providers/manifests.ts";
import { permittedAddress } from "../packages/providers/transport.ts";
import { token } from "./fixture-crypto.ts";
import { portalFixture } from "./portal-fixture.ts";
import { testApp } from "./rust-installation.ts";

test("profiles separate authentication, shared libraries, permissions and administrator policies", async (t) => {
  const { db, app } = await testApp(t, { origin: "https://nuvora.test" });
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
      id: (await call(admin, "users", { ...data, newProfile: {} }, 201)).id,
      cookie: await call("", "login", data),
    });
  }
  const alice = users[0]!,
    bob = users[1]!;
  assert.ok(!("canRecord" in (await call(alice.cookie, "me"))));
  const profile = await call(admin, "admin/profiles", { name: "Kids", pin: "5681" });
  const id = profile.id;
  const grant = (account: number, revision: number, settings: boolean, watch = true) =>
    call(
      admin,
      "admin/profiles/" + id + "/access",
      { revision, account, settings, sources: settings, watch },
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
  await call(alice.cookie, "users/" + alice.id, { disabled: false }, 403, "PUT");
  await call(admin, "users/" + alice.id, { disabled: false }, 200, "PUT");
  const data = "#EXTINF:-1,News\nhttps://rec.invalid/live/a.m3u8";
  const upload = (await call(alice.cookie, "playlist-uploads", data)).upload;
  const list = (await call(alice.cookie, "playlists", { name: "Recorder", upload })).id;
  const channel = (await call(alice.cookie, "library?playlist=" + list)).items[0];
  const capture = "media/" + channel.id + "/capture";
  assert.equal((await call(alice.cookie, capture)).allowed, true);
  assert.equal((await call(bob.cookie, capture)).allowed, true);
  const started = await call(bob.cookie, capture, {}, 201);
  await call(bob.cookie, "playback/" + started.playbackId, undefined, 204, "DELETE");
  await call(alice.cookie, "playlists/" + list, { revision: 1 }, 200, "DELETE");
  await call(alice.cookie, "profiles/" + alice.id + "/unlock", {});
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
  const set = (cookie: string, value: string, name = "decoder") =>
    call(cookie, "sync/push", {
      epoch,
      edits: [{ name, value, base: 0, id: randomUUID() }],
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
  const quality = "recordingQuality";
  assert.equal((await set(alice.cookie, "Best", quality)).results[0].status, "ok");
  const rule = { mode: "lock", profile: id, name: quality };
  await call(admin, "admin/settings", { ...rule, value: "invalid" }, 400, "PUT");
  await call(admin, "admin/settings", { ...rule, value: "720p" }, 200, "PUT");
  assert.equal((await call(bob.cookie, "sync/snapshot")).locks.recordingQuality, "720p");
  assert.equal((await set(alice.cookie, "1080p", quality)).results[0].status, "locked");
  await call(bob.cookie, "admin/profiles", undefined, 403);
  await call(bob.cookie, "connections/plex/link", {}, 403);
  await call(bob.cookie, "connections/plex/servers", { ticket: "ineligible" }, 403);
  await call(
    bob.cookie,
    "connections",
    {
      label: "Denied",
      kind: "jellyfin",
      endpoint: { url: "https://media.invalid", username: "test", password: "unused" },
    },
    403,
  );
  const secret = token();
  const config = {
    kind: "m3u",
    label: "News",
    profiles: [id],
    endpoint: { url: "https://fixture.invalid/list?secret=" + secret },
  };
  await call(admin, "admin/connections", { ...config, mode: "direct" }, 400);
  await t.test(
    "Direct indexing stays on devices, profile activity survives revocation and stale positions lose",
    async () => {
      const spec = { ...config, label: "Handheld", parts: 3, mode: "direct", expose: true };
      const selected = await call(admin, "admin/connections", spec);
      const path = "connections/" + selected.id;
      const direct = await call(alice.cookie, path + "/direct", {});
      assert.equal(direct.url, spec.endpoint.url);
      assert.equal(direct.parts, 3);
      await call(bob.cookie, path + "/direct-layout", { revision: 1, layout: {} }, 403, "PUT");
      await call(
        alice.cookie,
        path + "/direct-layout",
        { revision: 1, layout: { selected: { vod: [] } } },
        200,
        "PUT",
      );
      assert.deepEqual((await call(bob.cookie, path + "/direct", {})).layout, {
        selected: { vod: [] },
      });
      await call(admin, "admin/" + path + "/refresh", {}, 409);
      const ref = token(),
        activity = path + "/direct-activity";
      const position = { revision: 1, ref, position: 0, seconds: 90, completed: false };
      await call(alice.cookie, activity, position, 200, "PUT");
      await call(bob.cookie, activity, position, 409, "PUT");
      await call(bob.cookie, activity, { revision: 1, ref, favorite: true }, 200, "PUT");
      const state = async () => (await call(alice.cookie, activity, { revision: 1 })).items[0];
      assert.equal((await state()).seconds, 90);
      assert.equal((await state()).favorite, true);
      await call(admin, activity, { revision: 1 }, 404);
      await call(alice.cookie, path + "/enabled", { enabled: false }, 200, "PUT");
      await call(alice.cookie, path + "/direct", {}, 404);
      await call(alice.cookie, path + "/enabled", { enabled: true }, 200, "PUT");
      assert.equal((await state()).favorite, true);
      await call(admin, "admin/" + path + "?revision=1", undefined, 200, "DELETE");
    },
  );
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
  assert.equal(client.providerProgress, false);
  const choices = await call(admin, "admin/profiles/" + id + "/options");
  assert.equal(choices.direct.length, 1);
  assert.match(choices.direct[0].ref, /^[a-f0-9]{64}$/);
  assert.ok(!JSON.stringify(choices).includes(secret));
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
      let lists = 0,
        guides = 0;
      let reports = 0;
      let episodeRequests = 0;
      let episodeReply: string | undefined;
      let modified: number | undefined;
      let movieName = "Harbor";
      let moviePadding = 0;
      let mutations: Array<{
        stream_id: number;
        name: string;
        category_id: number;
        container_extension: string;
      }> = [];
      const categories = [
        { category_id: 4, category_name: "Movies" },
        { category_id: 5, category_name: "Action" },
        { category_id: 6, category_name: "Movies" },
      ];
      let seriesAvailable = true;
      let exports = 0;
      const leases: string[] = [];
      let etag = "one";
      const conditional: string[] = [];
      let feedRows = Array.from({ length: 20 }, (_, i) => i);
      let interrupted = false;
      const server = createServer((req, res) => {
        if (req.url?.startsWith("/conditional")) {
          const prior = req.headers["if-none-match"] ?? "";
          conditional.push(prior);
          const tag = JSON.stringify(etag);
          res.setHeader("etag", tag);
          if (prior === tag) return res.writeHead(304).end();
          const rows = feedRows
            .map(
              (n) =>
                `#EXTINF:60 group-title="Films",Film ${n} (2025)\nhttps://movie.invalid/movie/${n}.mp4\n`,
            )
            .join("");
          return res.end(rows + (interrupted ? "#EXTINF:60,Truncated\n" : ""));
        }
        if (portalFixture(req, res, true)) return;
        if (req.url === "/Sessions/Playing/Progress" && req.method === "POST") {
          reports++;
          return res.writeHead(204).end();
        }
        if (req.url === "/poster")
          return res.writeHead(200, { "Content-Type": "image/png" }).end("private image");
        if (req.url?.startsWith("/player_api.php?")) {
          const params = new URL(req.url, "http://fixture").searchParams;
          if (params.get("password") !== secret) return res.writeHead(401).end();
          switch (params.get("username")) {
            case "rejected":
              return res.end(JSON.stringify({ user_info: { auth: 0, message: secret } }));
            case "expired":
              return res.end(JSON.stringify({ user_info: { auth: true, exp_date: "123" } }));
            case "disabled":
              return res.end(JSON.stringify({ user_info: { auth: "1", status: "Disabled" } }));
            case "legacy":
              return res.writeHead(404).end();
            case "website":
              return res.end("<html>sign in</html>");
          }
          switch (params.get("action")) {
            case null:
              return res.end(JSON.stringify({ user_info: { auth: 1 } }));
            case "get_vod_categories":
              if (params.get("username") === "changes") return res.end(JSON.stringify(categories));
              if (params.get("username") !== "combined") return res.writeHead(500).end();
              return res.end(JSON.stringify([{ category_id: 4, category_name: "Movies" }]));
            case "get_vod_streams":
              if (params.get("username") === "changes") return res.end(JSON.stringify(mutations));
              if (!movieName) return res.end("[]");
              // Count every input row, even those omitted for lack of an ID.
              // Only the final row needs to reach the database in this test.
              res.write("[" + "{},".repeat(moviePadding));
              return res.end(
                JSON.stringify({
                  stream_id: 29,
                  name: movieName,
                  category_id: 4,
                  year: 2020,
                  container_extension: "mp4",
                }) + "]",
              );
            case "get_series_categories":
              return res.end(JSON.stringify([{ category_id: "10", category_name: "Drama" }]));
            case "get_series":
              if (!seriesAvailable) return res.end("[]");
              return res.end(
                JSON.stringify([
                  {
                    series_id: 12,
                    category_id: 10,
                    name: "Garden",
                    tmdb_id: 459,
                    last_modified: modified,
                  },
                ]),
              );
            case "get_series_info":
              episodeRequests++;
              if (episodeReply) return res.end(episodeReply);
              {
                const rows = [
                  {
                    id: 8,
                    episode_num: 1,
                    title: "Pilot",
                    container_extension: "mkv",
                    info: {
                      video: { codec_name: "h264", avg_frame_rate: "24000/1001" },
                      audio: { codec_name: "ac3", channels: 6 },
                    },
                  },
                ];
                // Exercise both shapes across the initial expansion and refresh.
                const episodes =
                  episodeRequests % 2 === 0
                    ? [[], rows]
                    : { 0: [{ id: 7, episode_num: 1 }], "01": rows };
                return res.end(JSON.stringify({ episodes }));
              }
            default:
              return res.writeHead(500).end();
          }
        }
        if (req.url === "/list") lists++;
        if (req.url === "/guide") guides++;
        if (req.url === "/index") return res.writeHead(302, { Location: "/list" }).end();
        if (
          req.method === "POST" &&
          ["/Users/AuthenticateByName", "/emby/Users/AuthenticateByName"].includes(req.url ?? "")
        ) {
          const header = String(
            req.headers[req.url?.startsWith("/emby") ? "x-emby-authorization" : "authorization"],
          );
          let body = "";
          req
            .setEncoding("utf8")
            .on("data", (chunk) => {
              body += chunk;
            })
            .on("end", () => {
              if (
                !header.includes('DeviceId="') ||
                body !== JSON.stringify({ Username: "test-user", Pw: "fixture-password" })
              )
                return res.writeHead(401).end();
              res.end(JSON.stringify({ User: { Id: "viewer" }, AccessToken: secret }));
            });
          return;
        }
        if (
          req.url === "/dav/" &&
          req.method === "PROPFIND" &&
          req.headers.depth === "1" &&
          req.headers.authorization ===
            "Basic " + Buffer.from("viewer:" + secret).toString("base64")
        )
          return res.writeHead(207).end();
        if (req.url === "/library/sections" && req.headers["x-plex-token"] === secret)
          return res.end("<MediaContainer/>");
        if (
          req.url?.startsWith("/emby/Users/viewer/Items?") &&
          req.headers["x-emby-token"] === secret
        )
          return res.end('{"Items":[]}');
        if (
          (req.url === "/3/configuration" ||
            req.url === "/downloads" ||
            req.url === "/manifest.json") &&
          req.headers.authorization === "Bearer " + secret
        )
          return res.end("{}");
        if (req.url?.startsWith("/get.php?")) {
          exports++;
          if (req.url.startsWith("/get.php?username=legacy&password=" + secret + "&")) {
            res.write("#EX");
            setImmediate(() => res.end("TM3U\n"));
            return;
          }
          if (req.url.startsWith("/get.php?username=website&"))
            return res.end("<html>sign in</html>");
          return res.writeHead(403).end();
        }
        if (req.url?.startsWith("/live.m3u8?lease=") || req.url === "/portal-guide") {
          if (req.headers.cookie || req.headers.authorization) return res.writeHead(403).end();
          if (req.url === "/portal-guide")
            return res.end(
              '<tv><programme channel="demo" start="20261220210000 +0000" stop="20261220220000 +0000"><title>Fixtures</title></programme></tv>',
            );
          leases.push(req.url);
          return res.end("#EXTM3U\n#EXTINF:5,\nsecret.ts\n");
        }
        if (req.url === "/manifest.json")
          return res.end(
            JSON.stringify({
              id: "test.television",
              version: "1.0.0",
              name: "TV",
              types: ["movie", "tv", "series"],
              resources: ["catalog", "stream", "meta", "subtitles"],
              catalogs: [
                { id: "main", type: "tv", extra: [{ name: "date" }] },
                { id: "private", type: "movie" },
              ],
              behaviorHints: { epgProvider: true },
            }),
          );
        if (req.url === "/channels.m3u")
          return res.end(
            "#EXTM3U\n#EXTINF:-1,Station\nhttp://" + req.headers.host + "/private.m3u8\n",
          );
        if (req.url === "/catalog/tv/main/date=2026-12-23.json")
          return res.end(
            JSON.stringify({
              metasDetailed: [
                {
                  type: "tv",
                  id: "demo:tv",
                  name: "Station",
                  videos: [
                    {
                      title: "Evening",
                      startTime: "2026-12-23T18:00:00Z",
                      endTime: "2026-12-23T18:45:00Z",
                    },
                  ],
                },
              ],
            }),
          );
        if (req.url === "/hinted" && req.headers["user-agent"] === "TV")
          return res.end("#EXTM3U\n#EXTINF:2,\nhinted.ts\n");
        if (req.url === "/hinted.ts" && req.headers["user-agent"] === "TV")
          return res.end("segment");
        if (req.url === "/stream/series/custom%3A1.json" || req.url === "/stream/tv/demo%3Atv.json")
          return res.end(
            JSON.stringify({
              streams: [
                {
                  name: "Direct",
                  url: "http://" + req.headers.host + "/hinted",
                  behaviorHints: {
                    proxyHeaders: {
                      request: { "User-Agent": "TV" },
                      response: { "Content-Type": "application/vnd.apple.mpegurl" },
                    },
                  },
                },
                {
                  name: "Reject",
                  url: "https://cdn.invalid/private",
                  behaviorHints: { proxyHeaders: { request: { Authorization: "private" } } },
                },
                { infoHash: "private" },
              ],
            }),
          );
        if (req.url === "/subtitles/series/custom%3A1/filename=part%201.mp4.json")
          return res.end(
            JSON.stringify({
              subtitles: [{ id: "eng", lang: "eng", url: "https://cdn.invalid/private.sdh.vtt" }],
            }),
          );
        if (req.url === "/stream/movie/tt1234568.json")
          return res.end(
            JSON.stringify({
              streams: [{ title: "⛔ Spammy IP — private", url: "https://cdn.invalid/support" }],
            }),
          );
        if (req.url === "/stream/movie/tt1234567.json")
          res.end(
            JSON.stringify({
              streams: [
                {
                  name: "UHD\n2160p",
                  description: "AAC\nhttps://private.invalid/\n" + secret,
                  behaviorHints: { notWebReady: true },
                  url: "https://cdn.invalid/movie",
                },
                {
                  name: "HD",
                  url: "http://" + req.headers.host + "/private.m3u8",
                  behaviorHints: { notWebReady: false },
                },
              ],
            }),
          );
        else if (
          req.url === "/3/find/tt1234567?external_source=imdb_id" &&
          req.headers.authorization === "Bearer " + secret
        )
          res.end(
            JSON.stringify({ movie_results: [{ id: 14, overview: "A film" }], tv_results: [] }),
          );
        else if (
          req.url === "/3/movie/14/images?include_image_language=en,null" &&
          req.headers.authorization === `Bearer ${secret}`
        )
          res.end(
            JSON.stringify({
              id: 14,
              logos: [
                { iso_639_1: "en", file_path: "//untrusted.invalid/file.png" },
                { iso_639_1: null, file_path: "/generic.png" },
                { iso_639_1: "en", file_path: "/westward.png" },
              ],
            }),
          );
        else if (
          req.url?.startsWith("/Items?") &&
          (req.headers["x-emby-token"] === secret ||
            req.headers.authorization?.endsWith('Token="' + secret + '"'))
        )
          res.end(
            JSON.stringify({
              Items:
                new URL(req.url, root).searchParams.get("IncludeItemTypes") === "Series"
                  ? [{ Id: "7", Name: "Fixture", ProviderIds: { Imdb: "tt2345678" } }]
                  : [
                      {
                        Id: "11",
                        Name: "Fixture movie",
                        MediaSources: [
                          {
                            Id: "11",
                            Path: secret,
                            MediaStreams: [
                              {
                                Type: "Video",
                                Codec: "hevc",
                                VideoRangeType: "DOVIWithHDR10",
                                Width: 3840,
                                Height: 2160,
                                RealFrameRate: 23.976,
                              },
                              {
                                Type: "Audio",
                                Codec: "eac3",
                                Channels: 6,
                                Language: "eng",
                                DisplayTitle: secret,
                              },
                              { Type: "Audio", Codec: "aac", Channels: 2, Language: "fra" },
                              { Type: "Subtitle", Codec: "srt", Path: secret },
                            ],
                          },
                        ],
                        RunTimeTicks: 54_000_000_000,
                        ProviderIds: new URL(req.url, root).searchParams
                          .get("Fields")
                          ?.includes("ProviderIds")
                          ? { Imdb: "tt7654321" }
                          : {},
                      },
                      {
                        Id: "12",
                        Name: "Fixture fallback",
                        ProviderIds: { Imdb: "bad", Tmdb: "123" },
                      },
                      { Id: "13", Name: "Fixture unknown", ProviderIds: { Imdb: "invalid" } },
                      {
                        Id: "10",
                        SeriesId: "7",
                        SeriesName: "Fixture",
                        Name: "Pilot",
                        ProviderIds: { Tvdb: "98765", Tmdb: "123", Imdb: "tt1234567" },
                        ParentIndexNumber: 1,
                        IndexNumber: 1,
                      },
                      {
                        Id: "14",
                        SeriesId: "7",
                        SeriesName: "Fixture",
                        Name: "Followup",
                        ProviderIds: { Imdb: "tt8888888", Tmdb: "321" },
                        ParentIndexNumber: 1,
                        IndexNumber: 2,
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
            '#EXTINF:-1 tvg-id="abc" tvg-logo="http://' +
              req.headers.host +
              '/poster" group-title="Zulu",Fixture\nhttp://' +
              req.headers.host +
              '/private.m3u8\n#EXTINF:-1 group-title="Alpha",Other\nhttp://' +
              req.headers.host +
              "/other.ts\n#EXTINF:300,Skipped\nhttp://" +
              req.headers.host +
              "/movie/film.mp4\n",
          );
        else if (req.url === "/empty-guide") res.end("<tv/>");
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
      await t.test(
        "Xtream checks the account without exporting the catalog and rejects HTML and inactive accounts",
        async () => {
          for (const [username, expected] of [
            ["viewer", null],
            ["rejected", /rejected the login/],
            ["expired", /expired/],
            ["disabled", /not active/],
            ["wrong", /HTTP 401/],
            ["legacy", null],
            ["website", /M3U playlist/],
          ] as const) {
            const { id: checkId } = await call(admin, "admin/connections", {
              label: "Account check",
              profiles: [id],
              hours: 0,
              guideHours: 0,
              kind: "xtream",
              mode: "api",
              expose: true,
              lan: true,
              endpoint: { url: root, username, password: username === "wrong" ? "wrong" : secret },
            });
            const path = "admin/connections/" + checkId;
            const before = exports;
            const result = await call(admin, path + "/test", {}, expected ? 502 : 200);
            if (expected) assert.match(result.error, expected);
            else assert.equal(result.reachable, true);
            assert.equal(JSON.stringify(result).includes(secret), false);
            assert.equal(exports - before, ["legacy", "website"].includes(username) ? 1 : 0);
            if (username === "rejected" || username === "wrong" || username === "website") {
              const refresh = await call(admin, path + "/refresh", {}, 502);
              assert.equal(refresh.error, result.error);
              assert.equal(exports - before, username === "website" ? 2 : 0);
              const [saved] = await db.query<{ last_error: string }>(
                "SELECT last_error FROM connections WHERE id=$1",
                [checkId],
              );
              assert.equal(saved?.last_error, result.error);
            }
            await call(admin, path + "?revision=1", undefined, 200, "DELETE");
          }
        },
      );
      await t.test(
        "provider checks use the configured credentials and the correct API resource",
        async () => {
          for (const [kind, endpoint] of [
            ["webdav", { url: root + "/dav/", username: "viewer", password: secret }],
            ["xtream", { url: root, username: "viewer", password: secret }],
            ["plex", { url: root, key: secret }],
            ["emby", { url: root, key: secret, username: "viewer" }],
            ["metadata", { url: root, key: secret }],
            ["addon", { url: root + "/manifest.json", key: secret }],
            ["debrid", { url: root + "/downloads", key: secret }],
            ["m3u", { url: root + "/list" }],
          ] as const) {
            const { id } = await call(admin, "admin/connections", {
              label: "Test " + kind,
              kind,
              endpoint,
              lan: true,
            });
            const path = "admin/connections/" + id;
            await call(admin, path + "/test", {});
            await call(admin, path + "?revision=1", undefined, 200, "DELETE");
          }
          for (const [kind, endpoint] of [
            ["xtream", { url: root, username: "viewer" }],
            ["webdav", { url: root, password: secret }],
            ["addon", { url: root }],
            ["plex", { url: root }],
            ["jellyfin", { url: root, key: secret }],
            ["emby", { url: root, username: "viewer" }],
            ["metadata", { url: root }],
            ["debrid", { url: "https://api.real-debrid.com" }],
          ] as const)
            await call(
              admin,
              "admin/connections",
              { label: "Invalid", kind, endpoint, lan: true },
              400,
            );
        },
      );
      await t.test(
        "media server sign-in uses a POST once and keeps only token, ID and device",
        async () => {
          for (const kind of ["jellyfin", "emby"]) {
            const endpoint = { url: root, username: "test-user", password: "fixture-password" };
            const body = { kind, endpoint, lan: true, label: kind, hours: 0 };
            await call(
              admin,
              "admin/connections",
              { ...body, endpoint: { ...endpoint, password: "incorrect" } },
              400,
            );
            const saved = await call(admin, "admin/connections", body);
            const path = "admin/connections/" + saved.id;
            const data = await call(admin, path + "/reveal", { password: credentials.password });
            assert.deepEqual(data, {
              url: root,
              username: "viewer",
              key: secret,
              device: data.device,
            });
            assert.match(data.device, /^[a-f0-9]{32}$/);
            await call(admin, path + "/test", {});
            await call(admin, path + "?revision=1", undefined, 200, "DELETE");
          }
        },
      );
      await call(
        admin,
        "admin/connections",
        {
          label: "No shared reporting",
          kind: "jellyfin",
          lan: true,
          profiles: [id],
          providerProgress: true,
          endpoint: { url: root, key: secret, username: "viewer" },
        },
        400,
      );
      await t.test("only an opted-in personal server receives a saved position", async () => {
        const personal = {
          label: "My media",
          kind: "jellyfin",
          hours: 0,
          endpoint: { url: "https://personal.invalid", key: secret, username: "viewer" },
        };
        const created = await call(alice.cookie, "connections", personal);
        const path = "connections/" + created.id;
        // Only the administrator can approve the private fixture address.
        await call(
          admin,
          "admin/" + path,
          {
            ...personal,
            endpoint: { ...personal.endpoint, url: root },
            lan: true,
            revision: 1,
            providerProgress: true,
          },
          200,
          "PUT",
        );
        await call(alice.cookie, path + "/refresh", {});
        const pilot = (await call(alice.cookie, "library?kind=episode")).items[0];
        await call(
          alice.cookie,
          "media/" + pilot.id + "/progress",
          { seconds: 9, revision: pilot.revision },
          200,
          "PUT",
        );
        for (let i = 0; i < 100 && !reports; i++)
          await new Promise((resolve) => setTimeout(resolve, 10));
        assert.equal(reports, 1);
        await call(alice.cookie, path + "?revision=2", undefined, 200, "DELETE");
      });
      const jelly = await call(admin, "admin/connections", {
        label: "Family media",
        kind: "jellyfin",
        lan: true,
        profiles: [id],
        endpoint: { url: root, key: secret, username: "viewer" },
      });
      await call(admin, "admin/connections/" + jelly.id + "/test", {});
      await call(admin, "admin/connections/" + jelly.id + "/refresh", {});
      const versions = await call(
        alice.cookie,
        "library/versions?after=0&word=Fixture&providers=tt7654321",
      );
      const byTitle = (name: string) =>
        versions.items.find((row: { title: string }) => row.title === name);
      const movie = byTitle("Fixture movie");
      assert.equal(movie?.provider, "tt7654321");
      assert.equal(movie.connectionKind, "jellyfin");
      assert.equal(movie.category, "Movies");
      assert.equal(movie.duration, 5400);
      assert.equal(movie.mode, "full");
      const tracksPath = "media/" + movie.id + "/tracks";
      const materialized = () => db.query("SELECT id FROM media WHERE id=$1", [movie.id]);
      assert.deepEqual(await materialized(), []);
      await call(admin, tracksPath, undefined, 404);
      assert.deepEqual(await call(alice.cookie, tracksPath), {
        video: { width: 3840, height: 2160, codec: "hevc", range: "doviwithhdr10", fps: 23.976 },
        audio: [
          { codec: "eac3", channels: 6, language: "eng" },
          { codec: "aac", channels: 2, language: "fra" },
        ],
      });
      assert.deepEqual(await materialized(), []);
      assert.equal(byTitle("Fixture fallback")?.provider, "tmdb:123");
      assert.equal(byTitle("Fixture unknown")?.provider, "");
      assert.equal(byTitle("Fixture S01E02 Followup")?.provider, "tt2345678:1:2");
      assert.equal(
        versions.items.find((row: { kind: string }) => row.kind === "episode")?.provider,
        "tvdb:98765",
      );
      const episode = (await call(alice.cookie, "library?kind=episode")).items[0];
      assert.ok(episode.title.includes("Pilot"));
      await call(
        alice.cookie,
        "media/" + episode.id + "/progress",
        { seconds: 2, revision: episode.revision },
        200,
        "PUT",
      );
      assert.equal(reports, 1);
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
        endpoint: { url: root + "/manifest.json", playlist: root + "/channels.m3u" },
        addonDisabled: ["catalog:movie:private"],
      });
      const review = await call(admin, "admin/connections/inspect-addon", {
        id: addon.id,
        lan: true,
      });
      const sources = "admin/setting-sources";
      await call(alice.cookie, sources, undefined, 403);
      await call(alice.cookie, sources + "/" + addon.id, undefined, 403);
      const options = await call(admin, sources + "?profile=" + id);
      assert.ok(options.some((row: { addon: number }) => row.addon === addon.id));
      assert.ok(
        options.some((row: { order: string }) => row.order === "SERVER:connection-" + jelly.id),
      );
      assert.ok(!JSON.stringify(options).includes(secret));
      assert.deepEqual(await call(admin, sources + "/" + addon.id), {
        movie: true,
        series: true,
        meta: true,
      });
      assert.equal(review.playlist, true);
      assert.equal(review.catalogs[0].type, "tv");
      assert.equal(review.behaviorHints.epgProvider, true);
      assert.ok(!JSON.stringify(review).includes("channels.m3u"));
      const addonPath = "connections/" + addon.id + "/addon";
      const fetchAddon = (body: object, status = 200) =>
        call(alice.cookie, addonPath, { revision: 1, ...body }, status);
      await call(admin, addonPath, { resource: "manifest" }, 404);
      const info = await fetchAddon({ resource: "manifest" });
      assert.deepEqual(
        info.catalogs.map((row: { id: string }) => row.id),
        ["main"],
      );
      await fetchAddon({ resource: "catalog", type: "movie", id: "private" }, 404);
      await fetchAddon({ resource: "manifest", revision: 2 }, 404);
      const guide = { resource: "catalog", type: "tv", id: "main", extra: { date: "2026-12-23" } };
      assert.equal((await fetchAddon(guide)).metasDetailed[0].videos[0].title, "Evening");
      const live = await fetchAddon({ resource: "stream", type: "tv", id: "demo:tv" });
      const tuned = await call(
        alice.cookie,
        "connections/playback",
        { selection: live.streams[0].selection },
        201,
      );
      assert.equal((await app.inject({ url: new URL(tuned.url).pathname })).statusCode, 200);
      await call(alice.cookie, "playback/" + tuned.playbackId, undefined, 204, "DELETE");
      const playlist = await fetchAddon({ resource: "playlist" });
      assert.equal(playlist.metas[0].name, "Station");
      assert.ok(playlist.metas[0].streams[0].selection);
      const custom = { type: "series", id: "custom:1" };
      const streams = await fetchAddon({ ...custom, resource: "stream" });
      assert.ok(streams.streams[0].selection);
      const hinted = await call(
        alice.cookie,
        "connections/playback",
        { selection: streams.streams[0].selection },
        201,
      );
      const index = await app.inject({ url: new URL(hinted.url).pathname });
      assert.equal(index.statusCode, 200);
      const part = await app.inject({
        url: new URL(index.body.trim().split("\n").at(-1) ?? "").pathname,
      });
      assert.equal(part.headers["content-type"], "application/octet-stream");
      assert.equal(part.body, "segment");
      await call(alice.cookie, "playback/" + hinted.playbackId, undefined, 204, "DELETE");
      assert.ok(streams.streams[1].unsupported);
      assert.equal(streams.streams[2].unsupported, "Torrent");
      const captions = await fetchAddon({
        ...custom,
        resource: "subtitles",
        extra: { filename: "part 1.mp4" },
      });
      assert.ok(captions.subtitles[0].ticket);
      assert.equal(captions.subtitles[0].format, "vtt");
      assert.equal(captions.subtitles[0].sdh, true);
      assert.ok(!JSON.stringify([streams, captions, playlist]).includes("private"));
      await call(
        alice.cookie,
        "connections/playback",
        { selection: captions.subtitles[0].ticket },
        404,
      );
      const hide = (hidden: string[]) =>
        call(alice.cookie, addonPath + "-hidden", { revision: 1, hidden }, 200, "PUT");
      await hide(["series", "guide", "playlist"]);
      await call(
        alice.cookie,
        "connections/playback",
        { selection: playlist.metas[0].streams[0].selection },
        404,
      );
      await fetchAddon(guide, 404);
      await fetchAddon({ ...custom, resource: "stream" }, 404);
      await fetchAddon({ resource: "playlist" }, 404);
      await call(
        alice.cookie,
        "connections/playback",
        { selection: streams.streams[0].selection },
        404,
      );
      await hide([]);
      await fetchAddon({ resource: "catalog", type: "movie", id: "private" }, 404);
      await call(admin, "admin/connections", {
        label: "Metadata",
        kind: "metadata",
        profiles: [id],
        lan: true,
        endpoint: { url: root, key: secret },
      });
      assert.equal((await call(alice.cookie, "metadata/tt1234567")).movie.overview, "A film");
      assert.equal(
        (await call(alice.cookie, "metadata/tt1234567?type=movie")).movie.logo,
        "https://image.tmdb.org/t/p/w500/westward.png",
      );
      const choices = await call(alice.cookie, "connections/" + addon.id + "/streams", {
        type: "movie",
        video: "tt1234567",
      });
      assert.equal(choices.items[1].label, "HD");
      assert.equal(choices.items[0].label, "UHD\n2160p\nAAC");
      assert.deepEqual(
        await call(alice.cookie, "connections/" + addon.id + "/streams", {
          type: "movie",
          video: "tt1234568",
        }),
        { items: [], unavailable: "ip_blocked" },
      );
      assert.ok(!JSON.stringify(choices).includes("private"));
      const selected = { selection: choices.items[1].selection };
      await call(admin, "connections/playback", selected, 404);
      const addonPlay = await call(alice.cookie, "connections/playback", selected, 201);
      assert.equal((await app.inject({ url: new URL(addonPlay.url).pathname })).statusCode, 200);
      const reservation = "playback/" + addonPlay.playbackId;
      await call(alice.cookie, reservation + "/pause", {}, 204);
      assert.notEqual((await app.inject({ url: new URL(addonPlay.url).pathname })).statusCode, 200);
      await call(alice.cookie, reservation + "/resume", {}, 204);
      assert.equal((await app.inject({ url: new URL(addonPlay.url).pathname })).statusCode, 200);
      await call(admin, "admin/connections/" + addon.id + "?revision=1", undefined, 200, "DELETE");
      await call(alice.cookie, "connections/playback", selected, 404);
      await t.test(
        "Stalker verifies the registration, shares the catalog and opens only fresh permitted channels",
        async () => {
          const owner = (await call(admin, "me")).id;
          const config = {
            label: "Portal live",
            kind: "stalker",
            lan: true,
            profiles: [id, owner],
            endpoint: {
              url: root + "/fixture/portal.php",
              mac: "02:00:00:00:01:02",
              guide: root + "/portal-guide",
            },
            hours: 0,
            guideHours: 0,
          };
          const base = "admin/connections";
          for (const endpoint of [
            { ...config.endpoint, url: root + "/c/" },
            { ...config.endpoint, mac: "" },
            { ...config.endpoint, mac: "01:00:00:00:01:02" },
            { ...config.endpoint, mac: "00:00:00:00:00:00" },
          ])
            await call(admin, base, { ...config, endpoint }, 400);
          await call(admin, base, { ...config, mode: "api", expose: true }, 400);
          const portal = await call(admin, base, config);
          const path = base + "/" + portal.id;
          const read = async (cookie: string) =>
            (await call(cookie, "library?kind=live")).items as { id: number; title: string }[];
          const assigned = await call(alice.cookie, "connections");
          assert.ok(!JSON.stringify(assigned).includes(config.endpoint.mac));
          assert.ok(
            !JSON.stringify(await db.query("SELECT * FROM connections")).includes(
              config.endpoint.mac,
            ),
          );
          await call(alice.cookie, "connections/" + portal.id + "/direct", {}, 404);
          await call(alice.cookie, path + "/refresh", {}, 403);
          await call(admin, path + "/test", {});
          await call(admin, path + "/refresh", {});
          const list = await read(alice.cookie);
          assert.deepEqual(list.map((r) => r.title).sort(), ["Bad link", "Portal News"]);
          assert.equal((await db.query("SELECT 1 FROM programmes WHERE channel='demo'")).length, 2);
          const news = list.find((r) => r.title === "Portal News");
          const other = (await read(admin)).find((r) => r.title === "Portal News");
          const bad = list.find((r) => r.title === "Bad link");
          assert.ok(news && other && bad);
          const play = (cookie: string, channel: number, status = 201) =>
            call(cookie, "media/" + channel + "/playback", {}, status);
          await play(alice.cookie, bad.id, 502);
          const first = await play(alice.cookie, news.id);
          const publicData = JSON.stringify(first);
          assert.ok(
            !publicData.includes("lease=") &&
              !publicData.includes(config.endpoint.mac) &&
              !publicData.includes("synthetic-") &&
              !publicData.includes("nuvora-portal"),
          );
          await play(admin, other.id, 409);
          const url = new URL(first.url).pathname;
          assert.equal((await app.inject({ url })).statusCode, 200);
          await call(alice.cookie, "playback/" + first.playbackId, undefined, 204, "DELETE");
          assert.equal((await app.inject({ url })).statusCode, 404);
          const second = await play(admin, other.id);
          assert.equal((await app.inject({ url: new URL(second.url).pathname })).statusCode, 200);
          assert.equal(new Set(leases).size, 2);
          await call(admin, "playback/" + second.playbackId, undefined, 204, "DELETE");
          await call(admin, path + "/refresh", {});
          assert.deepEqual(await read(alice.cookie), list);
          let revision = portal.revision;
          for (const end of ["03", "04", "05", "06"]) {
            const endpoint = { ...config.endpoint, mac: "02:00:00:00:01:" + end };
            const saved = await call(admin, path, { ...config, endpoint, revision }, 200, "PUT");
            revision = saved.revision;
            if (end === "06") await call(admin, path + "/refresh", {}, 502);
            else await call(admin, path + "/test", {}, 502);
            await play(alice.cookie, news.id, 502);
            assert.deepEqual(await read(alice.cookie), list);
          }
          await call(admin, path + "?revision=" + revision, undefined, 200, "DELETE");
          assert.deepEqual(await read(alice.cookie), []);
        },
      );
      await t.test(
        "Xtream requests only selected sections and opens non-special episodes once",
        async () => {
          const service = await call(admin, "admin/connections", {
            label: "Series only",
            kind: "xtream",
            lan: true,
            parts: 4,
            profiles: [id],
            endpoint: { url: root, username: "viewer", password: secret },
          });
          const path = "admin/connections/" + service.id;
          await call(admin, path + "/refresh", {});
          assert.equal(episodeRequests, 0);
          const row = (await call(alice.cookie, "profile-playlists")).find(
            (r: { connection: number }) => r.connection === service.id,
          );
          const quick = await call(alice.cookie, "profile-playlists?picker=1");
          const picked = quick.find((p: { id: number }) => p.id === row.id);
          assert.equal(picked.connectionKind, "xtream");
          assert.equal(picked.handle, row.handle);
          assert.equal(picked.entries, undefined);
          const shows = "playlists/" + row.id + "/shows";
          const show = (await call(alice.cookie, shows + "?kind=episode")).items[0];
          assert.equal(show.title, "Garden");
          assert.equal(show.provider, "tmdb:459");
          const byId = await call(alice.cookie, shows + "?kind=episode&q=other&provider=tmdb:459");
          assert.deepEqual(byId.items, [show]);
          const expanded = async () =>
            (
              await call(alice.cookie, "library/matches", {
                kind: "series",
                playlist: row.id,
                title: "Garden",
                providers: ["tmdb:459"],
              })
            ).items[0].expanded;
          assert.equal(await expanded(), false);
          episodeReply = "{}";
          await call(alice.cookie, shows + "/12/episodes", {}, 502);
          for (const episodes of [[], {}]) {
            episodeReply = JSON.stringify({ episodes });
            assert.equal((await call(alice.cookie, shows + "/12/episodes", {})).episodes, 0);
            assert.equal(await expanded(), false);
          }
          episodeReply = undefined;
          const beforeEpisodes = episodeRequests;
          for (let i = 0; i < 2; i++)
            assert.equal((await call(alice.cookie, shows + "/12/episodes", {})).episodes, 1);
          assert.equal(episodeRequests, beforeEpisodes + 1);
          assert.equal(await expanded(), true);
          const match =
            "library/versions?after=0&word=other&providers=tmdb:459:1:1&playlist=" + row.id;
          const found = (await call(alice.cookie, match)).items;
          assert.equal(found.length, 1);
          assert.equal(found[0].provider, "tmdb:459:1:1");
          assert.deepEqual((await call(alice.cookie, match + "&kind=episode")).items, found);
          assert.deepEqual((await call(alice.cookie, match + "&kind=vod")).items, []);
          assert.deepEqual((await call(admin, match)).items, []);
          const pilot = (await call(alice.cookie, "library?playlist=" + row.id)).items[0];
          assert.deepEqual(await call(alice.cookie, "media/" + pilot.id + "/tracks"), {
            video: { codec: "h264", fps: 23.976 },
            audio: [{ codec: "ac3", channels: 6 }],
          });
          assert.equal(
            (await call(alice.cookie, "library?playlist=" + row.id)).items[0].title,
            "Garden S01E01 Pilot",
          );
          await call(admin, "media/" + pilot.id + "/tracks", undefined, 404);
          assert.equal(episodeRequests, beforeEpisodes + 1);
          // Missing timestamps invalidate exactly the expanded show, without restaging it.
          const stagedBefore = await db.query("SELECT last_value FROM playlist_stage_seq_seq");
          assert.deepEqual(
            await db.query("SELECT ref FROM unversioned_expansions WHERE playlist=$1", [row.id]),
            [{ ref: "12" }],
          );
          await call(admin, path + "/refresh", {});
          assert.deepEqual(
            await db.query("SELECT last_value FROM playlist_stage_seq_seq"),
            stagedBefore,
          );
          assert.deepEqual(
            await db.query("SELECT ref FROM unversioned_expansions WHERE playlist=$1", [row.id]),
            [],
          );
          assert.deepEqual((await call(alice.cookie, match)).items, []);
          assert.equal(await expanded(), false);
          await call(alice.cookie, "media/" + pilot.id + "/tracks", undefined, 404);
          const beforeReload = episodeRequests;
          assert.equal((await call(alice.cookie, shows + "/12/episodes", {})).episodes, 1);
          assert.equal((await call(alice.cookie, match)).items.length, 1);
          assert.equal(episodeRequests, beforeReload + 1);
          modified = 1700000000;
          await call(admin, path + "/refresh", {});
          assert.deepEqual((await call(alice.cookie, match)).items, []);
          await call(alice.cookie, shows + "/12/episodes", {});
          const cached = episodeRequests;
          const rows = () =>
            db.query<{ media: number; item: string; show: string }>(
              "SELECT media,i.xmin::text AS item,s.xmin::text AS show FROM playlist_items i JOIN playlist_shows s USING(playlist,series) WHERE i.playlist=$1",
              [row.id],
            );
          const before = await rows();
          assert.equal(before.length, 1);
          const seq = () => db.query("SELECT last_value FROM playlist_stage_seq_seq");
          const previousSeq = await seq();
          await call(admin, path + "/refresh", {});
          assert.deepEqual(await seq(), previousSeq);
          assert.deepEqual(await rows(), before);
          assert.equal((await call(alice.cookie, shows + "/12/episodes", {})).episodes, 1);
          assert.equal(episodeRequests, cached);
          const request = {
            kind: "episode",
            playlist: row.id,
            title: "Translated",
            providers: ["tmdb:459:1:1"],
            season: 1,
            episode: 1,
          };
          const exact = (await call(alice.cookie, "library/matches", request)).items;
          assert.equal(exact[0].id, before[0]?.media);
          assert.deepEqual((await call(admin, "library/matches", request)).items, []);
          modified++;
          await call(admin, path + "/refresh", {});
          assert.deepEqual((await call(alice.cookie, "library/matches", request)).items, []);
          // A concurrent publication can hold this lock for much longer than
          // the picker budget. Return promptly and roll back the staged batch.
          const uploads = () =>
            db.query("SELECT token FROM playlist_uploads WHERE owner=$1 ORDER BY token", [id]);
          const priorUploads = await uploads();
          await db.transaction(async (q) => {
            await q("SELECT id FROM profiles WHERE id=$1 FOR NO KEY UPDATE", [id]);
            const reply = await call(alice.cookie, shows + "/12/episodes", {}, 504);
            assert.equal(reply.error, "Source check timed out");
            assert.deepEqual(await rows(), []);
            assert.deepEqual(await uploads(), priorUploads);
          });
          assert.equal(episodeRequests, cached + 1);
          await call(alice.cookie, shows + "/12/episodes", {});
          assert.equal(episodeRequests, cached + 2);
          assert.equal((await rows()).length, 1);
          modified = undefined;
          await call(admin, path + "?revision=1", undefined, 200, "DELETE");
        },
      );
      await t.test(
        "a changed Xtream section preserves other sources and an empty feed cannot erase the catalog",
        async () => {
          modified = 1700000000;
          const service = await call(admin, "admin/connections", {
            label: "Combined",
            kind: "xtream",
            lan: true,
            parts: 6,
            profiles: [id],
            endpoint: { url: root, username: "combined", password: secret },
          });
          const path = "admin/connections/" + service.id;
          const refresh = (status = 200) => call(admin, path + "/refresh", {}, status);
          await refresh();
          const playlist = (await call(alice.cookie, "profile-playlists")).find(
            (r: { connection: number }) => r.connection === service.id,
          ).id;
          const expand = () =>
            call(alice.cookie, "playlists/" + playlist + "/shows/12/episodes", {});
          const contents = async () =>
            db.query<{ media: number; kind: string; title: string; version: string }>(
              "SELECT media,kind,title,xmin::text AS version FROM playlist_items WHERE playlist=$1 UNION ALL SELECT v.id,v.kind,v.title,e.xmin::text FROM catalog_available v JOIN catalog_entries e USING(generation,slot) WHERE v.playlist=$1 ORDER BY kind",
              [playlist],
            );
          const entryCount = async () =>
            (await call(alice.cookie, "profile-playlists")).find(
              (r: { id: number }) => r.id === playlist,
            ).entries;
          await expand();
          const [pilot, film] = await contents();
          assert.equal(pilot?.kind, "episode");
          assert.equal(film?.title, "Harbor (2020)");
          const priorRequests = episodeRequests;
          moviePadding = 1_000_000;
          movieName = "Overflow";
          assert.match((await refresh(502)).error, /exceeded the size limit/);
          assert.deepEqual(await contents(), [pilot, film]);
          assert.equal(await entryCount(), 3);
          moviePadding = 999_999;
          movieName = "Lake";
          await refresh();
          moviePadding = 0;
          const [same, renamed] = await contents();
          assert.deepEqual(same, pilot);
          assert.equal(renamed?.title, "Lake (2020)");
          assert.equal(renamed?.media, film?.media);
          await expand();
          assert.equal(episodeRequests, priorRequests);
          assert.equal(await entryCount(), 3);
          // An empty movie section removes only its old memberships.
          movieName = "";
          await refresh();
          assert.deepEqual(await contents(), [pilot]);
          assert.equal(await entryCount(), 2);
          seriesAvailable = false;
          await refresh(422);
          assert.deepEqual(await contents(), [pilot]);
          assert.equal(await entryCount(), 2);
          movieName = "Pier";
          seriesAvailable = true;
          await refresh();
          const [, replacement] = await contents();
          seriesAvailable = false;
          await refresh();
          assert.deepEqual(await contents(), [replacement]);
          assert.equal(await entryCount(), 1);
          await call(alice.cookie, "playlists/" + playlist + "/shows/12/episodes", {}, 404);
          assert.deepEqual(
            (
              await call(alice.cookie, "library/matches", {
                playlist,
                kind: "vod",
                title: "Pier",
                year: 2020,
              })
            ).items.map((row: { id: number }) => row.id),
            [replacement?.media],
          );
          seriesAvailable = true;
          modified = undefined;
          await call(admin, path + "?revision=1", undefined, 200, "DELETE");
        },
      );
      await t.test(
        "incremental Xtream changes agree with a full publication across duplicates, removals, order and missing manifests",
        async () => {
          const service = await call(admin, "admin/connections", {
            label: "Mutations",
            kind: "xtream",
            lan: true,
            parts: 2,
            profiles: [id],
            endpoint: { url: root, username: "changes", password: secret },
          });
          const path = "admin/connections/" + service.id;
          const refresh = () => call(admin, path + "/refresh", {});
          const movie = (stream_id: number, category_id = 5) => ({
            stream_id,
            category_id,
            name: "Movie " + stream_id,
            container_extension: "mp4",
          });
          mutations = [
            movie(1, 4),
            movie(2, 6),
            movie(2, 5),
            ...Array.from({ length: 50 }, (_, i) => movie(3 + i)),
          ];
          await refresh();
          const [published] = await db.query<{ id: number }>(
            "SELECT id FROM playlists WHERE connection=$1",
            [service.id],
          );
          assert.ok(published);
          const playlist = published.id;
          const seq = async () =>
            Number(
              (
                await db.query<{ last_value: string }>(
                  "SELECT last_value FROM playlist_stage_seq_seq",
                )
              )[0]?.last_value,
            );
          const items = async () =>
            db.query<{ media: number; title: string; category: string; usable: boolean }>(
              "SELECT media,title,category,usable FROM playlist_items WHERE playlist=$1 UNION ALL SELECT id,title,category,usable FROM catalog_available WHERE playlist=$1 ORDER BY media",
              [playlist],
            );
          const start = await items();
          assert.equal(start.length, 52);
          assert.equal(start[1]?.category, "Movies");
          let mark = await seq();
          mutations.shift();
          await refresh();
          assert.equal(await seq(), mark);
          assert.equal((await items())[0]?.category, "Action");
          mutations.unshift(movie(70));
          mutations.push({ ...movie(4), name: "Revised" });
          await refresh();
          assert.equal(await seq(), mark);
          assert.equal(
            (await db.query("SELECT media FROM playlist_items WHERE playlist=$1", [playlist]))
              .length,
            1,
          );
          const revised = await items();
          assert.equal(revised.length, 52);
          assert.equal(revised.find((x) => x.title === "Revised")?.media, start[3]?.media);
          const beforeError = await db.query(
            "SELECT slot,digest FROM refresh_buckets WHERE playlist=$1 ORDER BY slot",
            [playlist],
          );
          mutations = [];
          await call(admin, path + "/refresh", {}, 422);
          assert.deepEqual(await items(), revised);
          assert.deepEqual(
            await db.query(
              "SELECT slot,digest FROM refresh_buckets WHERE playlist=$1 ORDER BY slot",
              [playlist],
            ),
            beforeError,
          );
          mutations = [
            movie(70),
            movie(2, 5),
            movie(2, 6),
            ...Array.from({ length: 50 }, (_, i) => movie(3 + i)),
          ];
          mutations[1] = { ...movie(2, 5), name: "Earlier" };
          await refresh();
          assert.equal((await items())[0]?.title, "Movie 2");
          const reference = await items();
          // Simulate loss of the derived comparison cache. The next changed
          // section must still discover the removed stream.
          await db.query("DELETE FROM refresh_buckets WHERE playlist=$1", [playlist]);
          mutations.shift();
          mark = await seq();
          await refresh();
          assert.equal(await seq(), mark);
          assert.ok(
            (await db.query("SELECT slot FROM refresh_buckets WHERE playlist=$1", [playlist]))
              .length > 0,
          );
          assert.deepEqual(
            await items(),
            reference.filter((x) => x.title !== "Movie 70"),
          );
          mark = await seq();
          await refresh();
          assert.equal(await seq(), mark);
          const [current] = await db.query<{ revision: number }>(
            "SELECT revision FROM playlists WHERE id=$1",
            [playlist],
          );
          assert.ok(current);
          await call(
            alice.cookie,
            "playlists/" + playlist + "/groups",
            { revision: current.revision, kind: "vod", code: "i:5", enabled: false },
            200,
            "PUT",
          );
          const selected = await items();
          assert.equal(selected[0]?.category, "Movies");
          assert.equal(selected.filter((x) => x.usable).length, 1);
          await call(admin, path + "?revision=1", undefined, 200, "DELETE");
        },
      );
      await t.test(
        "conditional managed playlists preserve edits, validate grants and reject partial replacements",
        async () => {
          const input = { label: "Conditional", kind: "m3u", lan: true, profiles: [id], parts: 2 };
          const endpoint = { url: root + "/conditional" };
          const connection = await call(admin, "admin/connections", { ...input, endpoint });
          const path = "admin/connections/" + connection.id;
          const refresh = (status = 200) => call(admin, path + "/refresh", {}, status);
          const rows = () =>
            db.query<{ title: string; media: number; version: string }>(
              "SELECT i.title,i.media,i.xmin::text AS version FROM playlist_items i JOIN playlists p ON p.id=i.playlist WHERE p.connection=$1 AND p.owner=$2 UNION ALL SELECT v.title,v.id,e.xmin::text FROM catalog_available v JOIN catalog_entries e USING(generation,slot) WHERE v.connection=$1 AND v.owner=$2 ORDER BY media",
              [connection.id, id],
            );
          await refresh();
          const original = await rows();
          assert.equal(original.length, 20);
          const [list] = await db.query<{ id: number }>(
            "SELECT id FROM playlists WHERE connection=$1",
            [connection.id],
          );
          assert.ok(list);
          assert.equal(
            (await call(alice.cookie, "library?q=Film&playlist=" + list.id)).items.length,
            20,
          );
          await call(admin, path, { ...input, label: "Renamed", revision: 1 }, 200, "PUT");
          await refresh();
          assert.deepEqual(conditional, ["", '"one"']);
          assert.deepEqual(await rows(), original);
          etag = "two";
          feedRows = [40, ...feedRows.slice(1)];
          interrupted = true;
          await refresh(502);
          assert.deepEqual(await rows(), original);
          interrupted = false;
          await refresh();
          const changed = await rows();
          assert.deepEqual(changed.slice(0, -1), original.slice(1));
          assert.equal(changed.at(-1)?.title, "Film 40 (2025)");
          assert.equal(conditional.at(-1), '"one"');
          await call(
            admin,
            path,
            { ...input, revision: 2, endpoint: { url: root + "/conditional-new" } },
            200,
            "PUT",
          );
          await refresh();
          assert.equal(conditional.at(-1), "");
          assert.equal((await rows()).length, 20);
          await call(admin, path + "?revision=3", undefined, 200, "DELETE");
        },
      );
      await t.test("a failed guide keeps the published playlist and its refresh time", async () => {
        const { id: connection } = await call(admin, "admin/connections", {
          label: "Guide retry",
          kind: "m3u",
          lan: true,
          profiles: [id],
          hours: 3,
          guideHours: 24,
          endpoint: { url: root + "/list", guide: root + "/empty-guide" },
        });
        const path = "admin/connections/" + connection;
        await call(admin, path + "/refresh", {}, 422);
        const [row] = await db.query<{ saved: boolean; missing: boolean; last_error: string }>(
          "SELECT refreshed IS NOT NULL AS saved, guided IS NULL AS missing, last_error FROM connections WHERE id=$1",
          [connection],
        );
        assert.equal(row?.saved, true);
        assert.equal(row?.missing, true);
        assert.match(row?.last_error ?? "", /empty or malformed/);
        await call(admin, path + "?revision=1", undefined, 200, "DELETE");
      });
      lists = 0;
      guides = 0;
      const service = await call(admin, "admin/connections", {
        label: "Sport",
        kind: "m3u",
        profiles: [id, (await call(admin, "me")).id],
        lan: true,
        capacity: 1,
        parts: 1,
        endpoint: { url: root + "/index", guide: root + "/guide" },
      });
      await call(admin, "admin/connections/" + service.id + "/refresh", {});
      assert.equal(lists, 1);
      assert.equal(guides, 1);
      const [managed] = (await call(alice.cookie, "profile-playlists")).filter(
        (p: { connection: number }) => p.connection === service.id,
      );
      assert.equal(managed.entries, 2);
      const path = "playlists/" + managed.id;
      const groups = () => call(alice.cookie, path + "/groups?kind=live");
      assert.equal((await groups()).items[0].name, "Zulu");
      const move = await call(
        alice.cookie,
        path + "/group-order",
        { revision: managed.revision, kind: "live", direction: "earlier", category: "Alpha" },
        200,
        "PUT",
      );
      assert.equal((await groups()).items[0].name, "Alpha");
      await call(
        alice.cookie,
        path + "/groups",
        { kind: "live", revision: move.revision, code: "n:Alpha", enabled: false },
        200,
        "PUT",
      );
      await call(admin, "admin/connections/" + service.id + "/refresh", {});
      assert.equal((await groups()).items[0].enabled, false);
      assert.equal((await call(admin, "library?kind=live")).items.length, 2);
      const channel = async (cookie: string) =>
        (await call(cookie, "library?kind=live")).items.find(
          (x: { title: string }) => x.title === "Fixture",
        ).id;
      const item = await channel(alice.cookie);
      const artwork = (await call(alice.cookie, "media-artwork", { ids: [item] })).items[0].url;
      assert.ok(!artwork.includes("/poster"));
      assert.equal((await app.inject({ url: new URL(artwork).pathname })).body, "private image");
      const play = await call(
        alice.cookie,
        "media/" + (await channel(alice.cookie)) + "/playback",
        {},
        201,
      );
      assert.ok(!JSON.stringify(play).includes("private"));
      await call(admin, "media/" + (await channel(admin)) + "/playback", {}, 409);
      assert.equal(play.connections, 1);
      const separate = await call(admin, "admin/connections", {
        label: "Second subscription",
        kind: "m3u",
        profiles: [id],
        lan: true,
        capacity: 1,
        parts: 1,
        endpoint: { url: root + "/index" },
      });
      await call(admin, "admin/connections/" + separate.id + "/refresh", {});
      const otherList = (await call(alice.cookie, "profile-playlists")).find(
        (p: { connection: number }) => p.connection === separate.id,
      );
      const otherItem = (await call(alice.cookie, "library?kind=live&playlist=" + otherList.id))
        .items[0];
      const otherPath = `media/${otherItem.id}/playback?playlist=${otherList.id}`;
      const secondSlot = await call(alice.cookie, otherPath, {}, 201);
      assert.ok(
        play.capacityKey && secondSlot.capacityKey && play.capacityKey !== secondSlot.capacityKey,
      );
      await call(alice.cookie, otherPath, {}, 409);
      await call(alice.cookie, "playback/" + secondSlot.playbackId, undefined, 204, "DELETE");
      await call(
        admin,
        "admin/connections/" + separate.id + "?revision=1",
        undefined,
        200,
        "DELETE",
      );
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

test("migration removes all recording flags while keeping existing profile grants", async (t) => {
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
  await db.exec(migrations.slice(36).join("\n"));
  const rows = await db.query(
    "SELECT column_name FROM information_schema.columns WHERE column_name IN ('can_record','recordable')",
  );
  assert.deepEqual(rows.rows, []);
  assert.equal((await db.query("SELECT * FROM profile_access")).rows.length, 4);
});
