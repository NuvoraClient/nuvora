import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { createServer } from "node:https";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { token } from "../server/security.ts";
import { addonFixture } from "./addon-fixture.ts";
import { sdkFixture } from "./addon-sdk.ts";
import { androidTLS } from "./android-tls.ts";
import { debridFixture } from "./debrid-fixture.ts";
import { fakePlex } from "./managed-fixture.ts";
import { mediaServerFixture } from "./media-server-fixture.ts";
import { metadataFixture } from "./metadata-fixture.ts";
import { portalFixture } from "./portal-fixture.ts";
import { androidServer } from "./rust-http.ts";
import { disposable } from "./rust-process.ts";
import { catalogFixture } from "./xtream-benchmark.ts";
import { xtreamFixture } from "./xtream-fixture.ts";

const rust = process.argv.includes("--rust");
const benchmark = process.argv.includes("--catalog");
const channels = process.argv.includes("--small") ? 10000 : 100000;
const database = rust ? disposable() : benchmark ? process.env.NUVORA_TEST_DATABASE_URL : undefined;
if (benchmark && !database && channels > 10000)
  throw Error(
    "Set NUVORA_TEST_DATABASE_URL to an empty disposable PostgreSQL database or pass --small",
  );
const dir = await mkdtemp(join(tmpdir(), "nuvora-android-"));
const db = await connect(undefined, database);
const app = rust
  ? await androidServer(db)
  : await createApp(db, {
      key: token(),
      secure: true,
      providerRequest: async (provider, path, options) => {
        if (provider.kind === "addon") {
          const name = new URL(provider.endpoint.url).hostname.split(".")[0];
          if (path.endsWith("manifest.json")) {
            return {
              id: "fixture." + name,
              name,
              version: "1.0.0",
              types: ["movie", "series"],
              resources:
                name === "captions"
                  ? ["subtitles"]
                  : [{ name: "stream", types: ["series"], idPrefixes: ["tt"] }],
              catalogs: [],
            };
          }
          if (path.startsWith("subtitles/"))
            return { subtitles: [{ id: "en", lang: "eng", url: "https://cdn.example/en.srt" }] };
          if (name === "episodes" && path.startsWith("stream/series/"))
            return { streams: [{ name: "HD", url: "https://cdn.example/episode.mp4" }] };
          throw Error("Unexpected addon resource");
        }
        if (
          provider.kind === "jellyfin" &&
          path === "/Users/AuthenticateByName" &&
          JSON.parse(options?.body ?? "{}").Pw === "fixture-password"
        )
          return { User: { Id: "media-user" }, AccessToken: "fixture-session-token" };
        if (
          provider.kind === "omdb" &&
          path.includes("i=tt1234567") &&
          provider.endpoint.key === "fixture-key"
        )
          return {
            Response: "True",
            Type: "movie",
            imdbID: "tt1234567",
            Title: "Mountain",
            Year: "2025",
            Plot: "A walk",
            imdbRating: "7.2",
          };
        return fakePlex(provider, path, options);
      },
    });
try {
  const { cert, key } = androidTLS(dir);
  const owner = { username: "owner", password: token() };
  const member = { username: "viewer", password: token() };
  async function post(path: string, payload: object, cookie = "") {
    const res = await app.inject({
      // Fixture provisioning and the Android client are distinct peers.
      remoteAddress: "192.0.2.6",
      method: "POST",
      url: `/api/${path}`,
      headers: {
        cookie,
        "x-nuvora": "1",
        "content-type": "application/json",
      },
      payload,
    });
    assert.ok(res.statusCode < 300, path);
    return res;
  }
  await post("setup", owner);
  const cookie = async (user: typeof owner) =>
    `nuvora=${(await post("login", user)).cookies[0]?.value}`;
  const admin = await cookie(owner);
  const syncUser = { username: "syncuser", password: token() };
  await post("users", { ...syncUser, newProfile: {} }, admin);
  const viewer = (await post("users", { ...member, newProfile: {} }, admin)).json();
  const lock = (
    await post("appearance-templates", { name: "Night", mode: "lock", theme: "dark" }, admin)
  ).json();
  const release = (
    await post("appearance-templates", { name: "Release", mode: "lock", theme: null }, admin)
  ).json();
  const other = await cookie(member);
  let revocations = 0;
  let offline = false;
  let offlineActivity = false;
  let offlineRenewal = false;
  let legacyGuide = false;
  let legacyArtwork = false;
  const personal = mediaServerFixture();
  const sdk = process.argv.includes("--sdk") ? sdkFixture() : null;
  const server = createServer(
    { key: await readFile(key), cert: await readFile(cert) },
    (req, res) => {
      if (metadataFixture(req, res)) return;
      if (sdk?.(req, res)) return;
      if (addonFixture(req, res)) return;
      if (debridFixture(req, res)) return;
      if (personal(req, res)) return;
      if (benchmark && catalogFixture(req, res, channels)) return;
      if (portalFixture(req, res) || xtreamFixture(req, res)) return;
      // Android may default empty writes to an unsupported form content type.
      if (
        req.url?.startsWith("/api/") &&
        req.url !== "/api/playlist" &&
        req.url.split("?")[0] !== "/api/playlist-uploads" &&
        req.url.split("?")[0] !== "/api/portal-uploads" &&
        !req.url.includes("/guide?revision=") &&
        req.method !== "GET" &&
        req.headers["content-type"] !== "application/json"
      ) {
        res.writeHead(415).end();
        return;
      }
      if (
        req.headers.cookie?.includes("nuvora_refresh=") &&
        req.url !== "/api/refresh" &&
        req.url !== "/api/logout"
      ) {
        res.writeHead(400).end();
      } else if (req.url === "/provider/redirect") {
        res.writeHead(302, { location: "/provider/playlist?token=test" }).end();
      } else if (req.url === "/provider/guide?token=guide-secret") {
        if (req.headers.cookie || req.headers["x-nuvora"]) res.writeHead(403).end();
        else
          res
            .writeHead(200)
            .end(
              '<tv><programme channel="regional" start="20300101010000 +0000" stop="20300101020000 +0000"><title>Forecast</title></programme></tv>',
            );
      } else if (req.url === "/provider/direct") {
        res.end(
          "#EXTM3U\n#EXTINF:90,Named movie\nhttps://media.invalid/demo.mp4\n#EXTINF:-1,News\nhttps://" +
            req.headers.host +
            "/live/news.m3u8",
        );
      } else if (req.url === "/live/news.m3u8") {
        res.end("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\none.ts\n#EXT-X-ENDLIST");
      } else if (req.url === "/live/one.ts") {
        const packet = Buffer.alloc(188);
        packet[0] = 0x47;
        res.end(packet);
      } else if (req.url === "/provider/playlist?token=test") {
        if (req.headers.cookie || req.headers["x-nuvora"]) res.writeHead(403).end();
        else
          res.writeHead(200).end("#EXTM3U\n#EXTINF:90,Named movie\nhttps://media.invalid/demo.mp4");
      } else if (req.url === "/fixture/expire") {
        void db
          .query(
            "UPDATE sessions SET access_expires=now() WHERE device LIKE 'Nuvora Android%' RETURNING id",
          )
          .then((rows) => res.writeHead(rows.length === 1 ? 204 : 500).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/legacy-artwork") {
        legacyArtwork = true;
        res.writeHead(204).end();
      } else if (legacyArtwork && req.url === "/api/me") {
        legacyArtwork = false;
        void app
          .inject({ url: "/api/me", headers: { cookie: req.headers.cookie } })
          .then((response) => {
            const { guideArtwork, ...member } = response.json();
            res.writeHead(response.statusCode).end(JSON.stringify(member));
          });
      } else if (req.url === "/fixture/legacy-guide") {
        legacyGuide = true;
        res.writeHead(204).end();
      } else if (legacyGuide && req.url?.startsWith("/api/guide/channel?")) {
        legacyGuide = false;
        res.writeHead(404).end();
      } else if (req.url === "/fixture/offline-renewal") {
        offlineRenewal = true;
        res.writeHead(204).end();
      } else if (offlineRenewal && req.url?.startsWith("/api/playback/") && req.method === "PUT") {
        offlineRenewal = false;
        res.writeHead(503).end();
      } else if (req.url === "/fixture/offline-activity") {
        offlineActivity = true;
        res.writeHead(204).end();
      } else if (offlineActivity && req.url?.endsWith("/direct-activity") && req.method === "PUT") {
        offlineActivity = false;
        res.writeHead(503).end();
      } else if (req.url === "/fixture/offline") {
        offline = true;
        res.writeHead(204).end();
      } else if (offline && (req.url === "/api/me" || req.url?.startsWith("/api/guide?"))) {
        offline = false;
        res.writeHead(503).end();
      } else if (req.url === "/fixture/lock" || req.url === "/fixture/release") {
        const template = req.url === "/fixture/lock" ? lock : release;
        void post(
          `appearance-templates/${template.id}/apply`,
          { revision: template.revision, members: [viewer.id] },
          admin,
        )
          .then(() => res.writeHead(204).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/pair-code") {
        // A cold Gradle build can take longer than a pairing code is valid.
        void post("pairing", {}, other)
          .then((response) => {
            const { code } = response.json();
            assert.match(code, /^[A-F0-9]{12}$/);
            res.writeHead(200, { "cache-control": "no-store" }).end(code);
          })
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/pair-expire") {
        void db
          .query("UPDATE pairing SET expires=now() RETURNING issuer")
          .then((rows) => res.writeHead(rows.length === 1 ? 204 : 500).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/playback-expire") {
        void db
          .query("UPDATE playbacks SET expires=now() RETURNING id")
          .then((rows) => res.writeHead(rows.length === 1 ? 204 : 500).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/playback-limit" || req.url === "/fixture/two-players") {
        void app
          .inject({
            url: `/api/users/${viewer.id}/playback-limit`,
            method: "PUT",
            headers: { cookie: admin, "x-nuvora": "1" },
            payload: { playbackLimit: req.url === "/fixture/two-players" ? 2 : 1 },
          })
          .then((result) => res.writeHead(result.statusCode === 200 ? 204 : 500).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/limit" || req.url === "/fixture/unlimited") {
        void app
          .inject({
            url: `/api/users/${viewer.id}/device-limit`,
            method: "PUT",
            headers: { cookie: admin, "x-nuvora": "1" },
            payload: { deviceLimit: req.url === "/fixture/limit" ? 1 : null },
          })
          .then((result) => res.writeHead(result.statusCode === 200 ? 204 : 500).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/deny" || req.url === "/fixture/allow") {
        void app
          .inject({
            url: `/api/users/${viewer.id}`,
            method: "PUT",
            headers: { cookie: admin, "x-nuvora": "1" },
            payload: { canImport: req.url === "/fixture/allow", disabled: false },
          })
          .then((result) => res.writeHead(result.statusCode === 200 ? 204 : 500).end())
          .catch(() => res.writeHead(500).end());
      } else if (req.url === "/fixture/revoke") {
        void (async () => {
          const sessions = (
            await app.inject({ url: "/api/devices", headers: { cookie: other } })
          ).json();
          const paired = sessions.find((s: { device: string }) =>
            s.device.startsWith("Nuvora Android"),
          );
          if (!paired) {
            res.writeHead(404).end();
            return;
          }
          const result = await app.inject({
            url: `/api/devices/${paired.id}`,
            method: "DELETE",
            headers: { cookie: other, "x-nuvora": "1" },
          });
          revocations++;
          res.writeHead(result.statusCode).end();
        })().catch(() => res.writeHead(500).end());
      } else app.routing(req, res);
    },
  );
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  try {
    const address = server.address();
    assert.ok(address && typeof address !== "string");
    const direct = { username: "directviewer", password: token() };
    await post("users", { ...direct, newProfile: {} }, admin);
    const profile = (
      await db.query<{ id: number }>(
        "SELECT p.id FROM profiles p JOIN accounts a ON p.created_for=a.id WHERE a.username='directviewer'",
      )
    )[0];
    assert.ok(profile);
    await post(
      "admin/connections",
      {
        label: "Private catalog",
        kind: "m3u",
        mode: "direct",
        expose: true,
        parts: 3,
        profiles: [profile.id],
        hours: 0,
        endpoint: { url: "https://127.0.0.1:" + address.port + "/provider/direct" },
      },
      admin,
    );
    const directSession = async () => {
      const res = await app.inject({
        method: "POST",
        url: "/api/login",
        headers: { "x-nuvora": "1" },
        remoteAddress: "192.0.2.7",
        payload: direct,
      });
      assert.equal(res.statusCode, 200);
      return res.cookies[0]?.value;
    };
    const child = spawn(
      "./gradlew",
      [
        ...(process.env.NUVORA_GRADLE_OFFLINE === "1" ? ["--offline"] : []),
        "--no-daemon",
        "--max-workers=4",
        ":app:testDebugUnitTest",
        "--rerun",
        "--tests",
        benchmark ? "*XtreamBenchmarkTest" : "*ServerContractTest",
      ],
      {
        cwd: "apps/android",
        stdio: "inherit",
        env: {
          ...process.env,
          NUVORA_CATALOG_SIZE: benchmark ? String(channels) : "",
          NUVORA_ADDON_SDK: sdk ? "1" : "",
          NUVORA_FIXTURE_ORIGIN: `https://127.0.0.1:${address.port}`,
          NUVORA_FIXTURE_CERT: cert,
          NUVORA_FIXTURE_PASSWORD: member.password,
          NUVORA_DIRECT_A: await directSession(),
          NUVORA_DIRECT_B: await directSession(),
          NUVORA_SYNC_PASSWORD: syncUser.password,
        },
      },
    );
    const [exit] = await once(child, "exit");
    assert.equal(exit, 0);
    if (benchmark) {
      const report = await readFile(
        "apps/android/app/build/test-results/testDebugUnitTest/TEST-dev.nuvora.player.XtreamBenchmarkTest.xml",
        "utf8",
      );
      for (const line of report.match(/CATALOG [^\n<]+/g) ?? []) console.log(line);
      assert.ok(report.includes("CATALOG completed"));
      assert.deepEqual(await db.query("SELECT 1 FROM playlist_uploads LIMIT 1"), []);
    } else {
      assert.equal(revocations, 1);
    }
  } finally {
    server.close();
  }
} finally {
  await app.close();
  await rm(dir, { recursive: true, force: true });
}
