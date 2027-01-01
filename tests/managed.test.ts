import assert from "node:assert/strict";
import test from "node:test";
import { fixedOrigins } from "../core/connections.ts";
import type { ProviderJson } from "../packages/providers/transport.ts";
import { decodeArchive, token } from "./fixture-crypto.ts";
import { fakePlex } from "./managed-fixture.ts";
import { testApp } from "./rust-installation.ts";

test("managed connections use scoped sign-in, cloud file identities and independent metadata services", async (t) => {
  const key = token();
  let changed = false;
  let approved = false;
  let empty = false;
  let resolutions = 0;
  let hold: Promise<void> | undefined;
  let scans = 0;
  const providerRequest: ProviderJson = async (provider, path, options) => {
    const { kind, endpoint } = provider;
    if (kind === "plex") {
      if (!approved && path === "/api/v2/pins/42") return { authToken: null };
      return fakePlex(provider, path, options);
    }
    const url = new URL(path, endpoint.url);
    const target = url.pathname;
    const film = { id: 42, name: kind + ".mp4", size: changed ? 30 : 20 };
    const link = "https://cdn.example/" + kind + ".mp4?ticket=temporary";
    if (target.endsWith("/requestdl")) {
      assert.equal(endpoint.key, undefined);
      assert.equal(url.searchParams.get("token"), key);
      assert.equal(url.searchParams.get("torrent_id"), "14");
      assert.equal(url.searchParams.get("file_id"), "42");
      resolutions++;
      return { success: true, data: link };
    }
    assert.equal(endpoint.key, key);
    if (target === "/v4/user" || target === "/api/account/info" || target === "/v1/api/user/me")
      return { success: true, status: "success", data: { id: "private-account" } };
    if (target === "/v4.1/magnet/status" && hold) {
      scans++;
      await hold;
    }
    if (target === "/v4.1/magnet/status" && options?.body === "status=ready")
      return {
        status: "success",
        data: {
          magnets: [
            { id: 14, statusCode: 4 },
            { id: 15, statusCode: 2 },
          ],
        },
      };
    if (target === "/v4/magnet/files" && options?.body === "id%5B%5D=14")
      return {
        status: "success",
        data: {
          magnets: [
            {
              id: 14,
              files: [
                {
                  n: "folder",
                  e: [{ n: film.name, s: film.size, l: "https://cloud.example/unlock" }],
                },
              ],
            },
          ],
        },
      };
    if (
      target === "/v4/link/unlock" &&
      options?.body === "link=https%3A%2F%2Fcloud.example%2Funlock"
    ) {
      resolutions++;
      return { status: "success", data: { link } };
    }
    if (path === "/api/folder/list")
      return { status: "success", content: empty ? [] : [{ type: "folder", id: 12 }] };
    if (path === "/api/folder/list?id=12")
      return {
        status: "success",
        content: [
          { type: "file", ...film },
          { type: "file", id: "33", name: "info.nfo", size: 1 },
          { type: "file", id: "35", name: "Mountain.2024.S02_E04.mp4", size: 5 },
        ],
      };
    if (path === "/api/item/details?id=42") {
      resolutions++;
      return { status: "success", ...film, link };
    }
    if (target === "/v1/api/downloads/mylist")
      return { success: true, data: [{ cached: true, download_type: "torrent", id: 14 }] };
    if (target === "/v1/api/torrents/myitem")
      return {
        success: true,
        data: {
          id: 14,
          download_present: true,
          files: [film, { ...film, name: "other.mp4", infected: true }],
        },
      };
    if (target === "/v4/login" && JSON.parse(options?.body ?? "{}").pin === "12345")
      return { data: { token: "fixture-tvdb-token" } };
    if (
      target.startsWith("/v4/search/remoteid/") &&
      options?.headers?.authorization === "Bearer fixture-tvdb-token"
    )
      return {
        data: [
          { movie: { name: "Movie", year: 2020, image: "https://artworks.thetvdb.com/movie.jpg" } },
        ],
      };
    if (target === "/graphql" && options?.body?.includes("tt1234567"))
      return {
        data: {
          title: {
            id: "tt1234567",
            titleType: { id: "movie" },
            titleText: { text: "Movie" },
            releaseYear: { year: 2020 },
            ratingsSummary: { aggregateRating: 8.3 },
          },
        },
      };
    if (target === "/" && url.searchParams.get("apikey") === key)
      return {
        Response: "True",
        Type: "movie",
        imdbID: url.searchParams.get("i"),
        Plot: "Synopsis",
        imdbRating: "7.2",
      };
    if (path === "/v3.2/movies/tt1234567?source=imdb")
      return {
        movieposter: [{ url: "https://assets.fanart.tv/poster.jpg" }],
        movielogo: [{ url: "https://untrusted.example/" + key }],
      };
    if (kind === "metadata") throw Error("Provider unavailable " + key);
    throw Error("Unexpected request");
  };
  const { db, app } = await testApp(t, {
    origin: "https://nuvora.test",
    provider: providerRequest,
  });
  let cookie = "";
  async function call(
    path: string,
    body?: object,
    status = 200,
    method: "POST" | "PUT" | "GET" | "DELETE" = body === undefined ? "GET" : "POST",
  ) {
    const response = await app.inject({
      url: "/api/" + path,
      method,
      headers: { "x-nuvora": "1", cookie },
      payload: body,
    });
    assert.equal(response.statusCode, status, path + " " + response.body.slice(0, 100));
    if (path === "login") cookie = "nuvora=" + response.cookies[0]?.value;
    if (!path.endsWith("reveal")) {
      assert.ok(!response.body.includes(key));
      assert.ok(!response.body.includes("fixture-account-token"));
      assert.ok(!response.body.includes("fixture-server-token"));
    }
    return response.body ? response.json() : null;
  }
  const credentials = { username: "admin", password: token() };
  await call("setup", credentials, 201);
  await call("login", credentials);
  const profiles = [(await call("me")).profileId];
  const base = "admin/connections";
  await t.test(
    "Plex tickets require approval and are bound to scope, session and server",
    async () => {
      const { ticket, code } = await call(base + "/plex/link", {});
      assert.equal(code, "C7VF");
      const path = base + "/plex/servers";
      assert.equal((await call(path, { ticket })).pending, true);
      approved = true;
      await call("connections/plex/servers", { ticket }, 409);
      const { servers } = await call(path, { ticket });
      assert.equal(servers.length, 2);
      assert.equal(servers[0].host, "films.example:32400");
      const input = { label: "Plex", kind: "plex", plexSelection: servers[0].selection, hours: 0 };
      await call("connections", input, 409);
      await call(base, { ...input, endpoint: { url: "https://other.invalid" } }, 400);
      const saved = await call(base, { ...input, profiles });
      const revealed = await call(base + "/" + saved.id + "/reveal", {
        password: credentials.password,
      });
      assert.equal(revealed.key, "fixture-server-token");
      assert.equal(revealed.url, "https://films.example:32400");
      await call("login", credentials);
      await call(base, input, 409);
    },
  );
  await t.test(
    "new download providers index videos, resolve only on play and release failed leases",
    async () => {
      for (const kind of ["alldebrid", "torbox", "premiumize"] as const) {
        const direct = kind === "premiumize";
        const body = {
          kind,
          profiles,
          label: kind,
          hours: 0,
          endpoint: { url: fixedOrigins[kind], key },
          capacity: 1,
        };
        await call(base, { ...body, endpoint: { url: "https://other.invalid", key } }, 400);
        const { id } = await call(base, direct ? { ...body, mode: "api", expose: true } : body);
        const root = base + "/" + id;
        await call(root + "/test", {});
        const start = resolutions;
        if (kind === "alldebrid") {
          const blocked = Promise.withResolvers<void>();
          hold = blocked.promise;
          try {
            assert.equal((await call(root + "/refresh-job", {}, 202)).joined, false);
            assert.equal((await call(root + "/refresh-job", {}, 202)).joined, true);
            const active = (await call("admin/refresh-jobs")).find(
              (j: { connection: number }) => j.connection === id,
            );
            assert.ok(["queued", "running"].includes(active.state));
            assert.equal(active.finishedAt, null);
            assert.equal(active.nextRunAt, null);
          } finally {
            blocked.resolve();
          }
        } else await call(root + "/refresh-job", {}, 202);
        // Returning to the Dashboard uses a fresh request, even after completion.
        for (let i = 0; i < 100; i++) {
          const jobs = await call("admin/refresh-jobs");
          const current = jobs.find((job: { connection: number }) => job.connection === id);
          assert.ok(current);
          assert.notEqual(current.state, "failed");
          if (["done", "indexing"].includes(current.state)) {
            assert.ok(current.elapsedMs >= 0);
            assert.ok(Number.isFinite(Date.parse(current.finishedAt)));
            assert.equal(current.nextRunAt, null);
            assert.equal(current.nextRunKind, null);
            break;
          }
          assert.ok(i < 99);
          await new Promise((resolve) => setTimeout(resolve, 50));
        }
        if (kind === "alldebrid") {
          assert.equal(scans, 1);
          hold = undefined;
        }
        assert.equal(resolutions, start);
        const items = (await call("library?kind=vod")).items;
        const film = items.find((item: { title: string }) => item.title === kind + ".mp4");
        assert.ok(film);
        assert.equal(items.length, 1);
        const path = "media/" + film.id + "/playback";
        changed = true;
        await call(path, {}, 502);
        changed = false;
        const playback = await call(path, {}, 201);
        assert.equal(new URL(playback.url).hostname, direct ? "cdn.example" : "nuvora.test");
        assert.equal(playback.url.includes("temporary"), direct);
        assert.ok(resolutions > start);
        await call("playback/" + playback.playbackId, undefined, 204, "DELETE");
        if (kind === "premiumize") {
          assert.equal((await call("library?kind=episode")).items.length, 1);
          const [row] = await db.query(
            "SELECT season,episode FROM video_memberships WHERE kind='episode'",
          );
          assert.deepEqual(row, { season: 2, episode: 4 });
          empty = true;
          await call(root + "/refresh", {});
          const updated = (await call("admin/refresh-jobs")).find(
            (j: { connection: number }) => j.connection === id,
          );
          assert.ok(Number.isFinite(Date.parse(updated.finishedAt)));
          assert.equal(updated.elapsedMs, null);
          assert.equal((await call("library?kind=vod")).items.length, 0);
        }
        await call("connections/" + id + "/enabled", { enabled: false }, 200, "PUT");
        assert.equal((await call("library?kind=vod")).items.length, 0);
      }
    },
  );
  await t.test(
    "refresh times use the earliest eligible timer, backoff or queued retry",
    async () => {
      const { id } = await call(base, {
        label: "Timed library",
        kind: "m3u",
        endpoint: { url: "https://example.invalid/playlist" },
        profiles,
        hours: 24,
        schedule: { zone: "UTC", cron: "35 7 * * *" },
      });
      const read = async () =>
        (await call("admin/refresh-jobs")).find((j: { connection: number }) => j.connection === id);
      const pending = await read();
      assert.equal(pending.state, "scheduled");
      assert.equal(pending.finishedAt, null);
      assert.equal(pending.nextRunKind, "library");
      assert.equal(new Date(pending.nextRunAt).toISOString().slice(11, 16), "07:35");
      await db.query(
        `UPDATE connections SET refresh_due=NULL, refreshed=now(), refresh_finished=now(),
       guide_hours=2, guided=now() WHERE id=$1`,
        [id],
      );
      const complete = await read();
      assert.equal(complete.state, "done");
      assert.equal(complete.nextRunKind, "guide");
      assert.equal(Date.parse(complete.nextRunAt) - Date.parse(complete.finishedAt), 7200000);
      await db.query(
        `UPDATE connections SET guide_hours=0, refreshed=NULL, last_error='Refresh failed',
       lease=refresh_finished+interval '5 minutes' WHERE id=$1`,
        [id],
      );
      const failed = await read();
      assert.equal(failed.state, "failed");
      assert.equal(failed.nextRunKind, "library");
      assert.equal(Date.parse(failed.nextRunAt) - Date.parse(failed.finishedAt), 300000);
      await db.query("UPDATE connections SET lease=NULL WHERE id=$1", [id]);
      const due = await read();
      assert.equal(due.dueNow, true);
      assert.equal(due.nextRunAt, null);
      assert.equal(due.nextRunKind, "library");
      await db.query(
        `INSERT INTO catalog_jobs(version,connection,state,finished,due)
       SELECT version,$1,'retry',now(),now()+interval '30 minutes' FROM catalog_releases`,
        [id],
      );
      const retry = await read();
      assert.equal(retry.nextRunKind, "retry");
      assert.equal(Date.parse(retry.nextRunAt) - Date.parse(retry.finishedAt), 1800000);
      await db.query("DELETE FROM profile_connections WHERE connection=$1", [id]);
      assert.equal(await read(), undefined);
      await db.query("DELETE FROM connections WHERE id=$1", [id]);
    },
  );
  await t.test(
    "metadata remains available on provider failure and follows profile visibility",
    async () => {
      const path = "metadata/tt1234567?type=movie";
      assert.equal((await call(path)).available, false);
      let fanart = 0;
      for (const kind of ["tvdb", "imdb", "omdb", "fanart", "metadata"] as const) {
        const url =
          kind === "imdb"
            ? "https://imdb.example"
            : kind === "metadata"
              ? "https://api.themoviedb.org"
              : fixedOrigins[kind];
        const input = {
          label: kind,
          kind,
          endpoint: { url, key, ...(kind === "tvdb" ? { pin: "12345" } : {}) },
        };
        const { id } = await call("connections", input);
        if (kind === "fanart") fanart = id;
        if (kind === "tvdb" || kind === "omdb") await call("connections/" + id + "/test", {});
      }
      const selected = await call(path + "&provider=" + fanart);
      assert.deepEqual(selected.movie, { poster: "https://assets.fanart.tv/poster.jpg" });
      await call(path + "&provider=invalid", undefined, 404);
      const details = await call(path);
      assert.deepEqual(details.movie, {
        title: "Movie",
        year: 2020,
        rating: "8.3",
        overview: "Synopsis",
        poster: "https://assets.fanart.tv/poster.jpg",
      });
      assert.equal((await call("metadata/tt1234567?type=series")).available, false);
      await call("connections/" + fanart + "/enabled", { enabled: false }, 200, "PUT");
      assert.equal((await call(path + "&provider=" + fanart)).available, false);
      assert.equal((await call(path)).movie.poster, "https://artworks.thetvdb.com/movie.jpg");
      await call("metadata/tt1234567?type=invalid", undefined, 404);
    },
  );
  await t.test(
    "backup excludes provider secrets by default and restores encrypted cloud references",
    async () => {
      const password = token();
      const sections = ["providers"];
      const snapshot = async (secrets: boolean) => {
        const { name } = await call("backups", { password, sections, secrets });
        const { file } = await call("backups/" + name);
        return { name, data: JSON.stringify(await decodeArchive(file, password)) };
      };
      const baseline = (await snapshot(false)).data;
      for (const secret of [key, "fixture-server-token", "nuvora-cloud:"])
        assert.ok(!baseline.includes(secret));
      const { data: full, name } = await snapshot(true);
      assert.ok(!full.includes("nuvora-cloud:"));
      assert.ok(!full.includes("ticket=temporary"));
      const { review } = await call("backups/preview", { name, password });
      await call("backups/restore", { name, password, review, sections, replace: true });
      const service = (await call("connections")).items.find(
        (s: { kind: string }) => s.kind === "alldebrid",
      );
      await call("connections/" + service.id + "/enabled", { enabled: true }, 200, "PUT");
      const film = (await call("library?kind=vod")).items[0];
      const playback = await call("media/" + film.id + "/playback", {}, 201);
      assert.equal(new URL(playback.url).hostname, "nuvora.test");
      await call("playback/" + playback.playbackId, undefined, 204, "DELETE");
    },
  );
  await call("connections");
  await call("admin/connections");
  await call("audit");
  const persisted = JSON.stringify(await db.query("SELECT * FROM connections"));
  for (const secret of [key, "private-account", "fixture-account-token", "fixture-server-token"])
    assert.ok(!persisted.includes(secret));
});
