import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtemp, rename, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { endpointProblem } from "../core/connections.ts";
import { connect } from "../packages/database/index.ts";
import { permittedAddress, providerAddress } from "../packages/providers/transport.ts";
import { digest, token, vault } from "./fixture-crypto.ts";
import { rustHTTP } from "./rust-http.ts";
import { privateDatabase, testApp } from "./rust-installation.ts";
import { serverBinary } from "./rust-process.ts";

test("HTTP is available on configured connections without granting LAN access or allowing downgrades", () => {
  const endpoint = { url: "http://media.example:8096", username: "viewer", password: "fixture" };
  const provider = { kind: "jellyfin", lan: false, endpoint };
  for (const mode of ["direct", "api", "full"] as const) {
    assert.equal(endpointProblem("jellyfin", endpoint, mode), undefined);
    assert.equal(
      endpointProblem(
        "m3u",
        { url: "http://tv.example/list", guide: "http://tv.example/guide" },
        mode,
      ),
      undefined,
    );
  }
  assert.equal(
    endpointProblem("addon", { url: "http://addon.example/manifest.json" }, "direct"),
    undefined,
  );
  assert.ok(
    endpointProblem(
      "m3u",
      { url: "http://tv.example/list", guide: "ftp://tv.example/guide" },
      "direct",
    ),
  );
  const target = providerAddress(endpoint.url + "/movie", provider);
  assert.equal(target.local, false);
  assert.equal(permittedAddress("192.168.1.2", target.local), false);
  assert.throws(() => providerAddress("http://other.example/movie", provider));
  assert.throws(() =>
    providerAddress("http://media.example:8096/movie", {
      ...provider,
      endpoint: { url: "https://media.example:8096" },
    }),
  );
});

test("encrypted stream URLs reject modification and wrong keys", () => {
  const secrets = vault(token());
  const data = secrets.seal("https://example.invalid/");
  assert.throws(() => vault(token()).open(data));
  assert.throws(() => secrets.open(`${data.slice(0, -5)}abcd=`));
});

test("LAN deployments keep loopback Dashboard writes same-origin", async (t) => {
  const { app } = await testApp(t, { origin: "http://10.0.0.4:8787" });
  for (const host of [
    "localhost:8787",
    "127.0.0.1:8787",
    "10.0.0.4:8787",
    "localhost:3000",
    "elsewhere.invalid",
  ]) {
    for (const origin of [
      "http://localhost:8787",
      "http://localhost:3000",
      "http://127.0.0.1:8787",
      "http://10.0.0.4:8787",
      "http://elsewhere.invalid",
    ]) {
      const result = await app.inject({
        method: "POST",
        url: "/api/login",
        headers: { host, origin, "x-nuvora": "1" },
        payload: {},
      });
      assert.equal(
        result.statusCode,
        host.endsWith(":8787") && origin === "http://" + host ? 400 : 403,
      );
    }
  }
});

test("connected workflow enforces roles, ownership, permissions and revisions across restarts", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "nuvora-db-"));
  const key = token();
  const code = token();
  const url = await privateDatabase();
  const db = await connect(undefined, url);
  const server = (database: typeof db) =>
    rustHTTP(database, {
      NUVORA_DATABASE_URL: url,
      NUVORA_SETUP_CODE: code,
      NUVORA_MEDIA_KEY: key,
      NUVORA_HOME: dir,
    });
  let app = await server(db);
  t.after(async () => {
    await app.close();
    await rm(dir, { recursive: true, force: true });
  });
  async function api(
    method: "POST" | "GET" | "PUT" | "DELETE",
    path: string,
    expected: number,
    cookie = "",
    payload?: object | string,
    installation?: string,
    remoteAddress?: string,
  ) {
    const res = await app.inject({
      remoteAddress,
      method,
      url: `/api/${path}`,
      headers: {
        "x-nuvora": "1",
        ...(installation ? { "x-nuvora-installation": installation } : {}),
        cookie,
        ...(typeof payload === "string" ? { "content-type": "text/plain" } : {}),
      },
      payload,
    });
    assert.equal(res.statusCode, expected, `${path} ${res.body.slice(0, 200)}`);
    return res;
  }
  const admin = { username: "Owner", password: token() };
  const credentials = { username: "member", password: token() };
  const auth = async (user: typeof admin) =>
    `nuvora=${(await api("POST", "login", 200, "", user)).cookies[0]?.value}`;
  await t.test("one owner, no public registration or cross-site mutations", async () => {
    assert.equal(
      (await app.inject({ method: "POST", url: "/api/setup", payload: admin })).statusCode,
      403,
    );
    await api("POST", "setup", 403, "", admin);
    await api("POST", "setup", 201, "", { ...admin, code });
    await api("POST", "setup", 409, "", { ...admin, code });
    await api("GET", "users", 401);
    await api("POST", "login", 401, "", credentials);
    assert.ok((await api("GET", "openapi.json", 200)).json().paths["/api/setup"]);
  });
  const owner = await auth(admin);
  await api("POST", "users", 400, owner, { ...credentials, admin: true });
  const user = (await api("POST", "users", 201, owner, { ...credentials, newProfile: {} })).json();
  const client = await auth(credentials);
  const second = await auth(credentials);
  await t.test(
    "whole playlist switches groups, keeps shared streams and defaults new groups off",
    async () => {
      const stage = async (groups: string[]) =>
        (
          await api(
            "POST",
            "playlist-uploads?parts=5",
            200,
            owner,
            groups
              .map(
                (g, i) => `#EXTINF:-1 group-title="${g}",Station
https://station.invalid/live/${i < 2 ? 1 : i}.ts
`,
              )
              .join("") +
              `#EXTINF:-1 group-title="Drama" tvg-id="tmdb:459",Show
nuvora-show:12
#EXTINF:42,Movie
https://station.invalid/movie/2.mp4
`,
          )
        ).json().upload;
      const { id } = (
        await api("POST", "playlists", 200, owner, {
          name: "Channels",
          parts: 5,
          upload: await stage(["A", "B"]),
        })
      ).json();
      const path = `playlists/${id}`;
      const list = async () =>
        (await api("GET", `library?playlist=${id}`, 200, owner)).json().items.length;
      const toggle = async (revision: number, enabled: boolean, code?: string) =>
        api("PUT", `${path}/groups`, 200, owner, { kind: "live", revision, enabled, code });
      assert.equal(
        (
          await api("GET", `${path}/shows?kind=episode&q=other&provider=tmdb:459`, 200, owner)
        ).json().items[0].provider,
        "tmdb:459",
      );
      assert.deepEqual(
        (await api("GET", `${path}/shows?kind=episode&q=%25`, 200, owner)).json().items,
        [],
      );
      assert.equal(
        (await api("GET", `${path}/shows?kind=episode`, 200, owner)).json().items[0].ref,
        "12",
      );
      assert.equal(
        (await api("GET", `${path}/groups?kind=live`, 200, owner)).json().items.length,
        2,
      );
      await api("GET", `${path}/groups?kind=live`, 404, client);
      await toggle(1, false, "n:A");
      assert.equal(await list(), 1);
      await toggle(2, false, "n:B");
      assert.equal(await list(), 0);
      await api("PUT", path, 200, owner, {
        revision: 3,
        upload: await stage(["Zulu", "B", "Cinema", "Alpha"]),
      });
      assert.equal(await list(), 0);
      await toggle(4, true);
      assert.equal(await list(), 3);
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${id}`, 200, owner)).json().groups,
        ["Zulu", "Cinema", "Alpha"],
      );
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${id}&q=NE`, 200, owner)).json().groups,
        ["Cinema"],
      );
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${id}&afterGroup=Cinema`, 200, owner)).json()
          .groups,
        ["Alpha"],
      );
      assert.deepEqual(
        (await api("GET", `${path}/groups?kind=live`, 200, owner))
          .json()
          .items.map((row: { name: string }) => row.name),
        ["Zulu", "B", "Cinema", "Alpha"],
      );
      await api("DELETE", path, 200, owner, { revision: 5 });
    },
  );
  await t.test("DASH alternatives stay private until authorized playback", async () => {
    const file = `#EXTINF:-1 nuvora-m3u8="https://media.invalid/channel.m3u8?secret=private",DashStation
#KODIPROP:inputstream.adaptive.manifest_type=mpd
https://media.invalid/manifest
`;
    const upload = (await api("POST", "playlist-uploads", 200, owner, file)).json().upload;
    const staged = await db.query(
      "SELECT address,metadata FROM playlist_stage WHERE upload=$1 UNION ALL SELECT encode(body,'escape'),NULL FROM upload_frames WHERE upload=$1",
      [upload],
    );
    assert.ok(staged.length && !JSON.stringify(staged).includes("private"));
    const { id } = (await api("POST", "playlists", 200, owner, { name: "Sports", upload })).json();
    const rows = (await api("GET", `library?playlist=${id}`, 200, owner)).json().items;
    assert.ok(!JSON.stringify(rows).includes("private"));
    const path = `media/${rows[0].id}/playback`;
    await api("POST", path, 404, client);
    const stream = (await api("POST", path, 201, owner)).json();
    assert.equal(stream.url, "https://media.invalid/manifest");
    assert.deepEqual(stream.formats, {
      dash: true,
      m3u8: "https://media.invalid/channel.m3u8?secret=private",
    });
    await api("DELETE", `playback/${stream.playbackId}`, 204, owner);
    await api("DELETE", `playlists/${id}`, 200, owner, { revision: 1 });
  });
  await t.test(
    "overview counts signed-in accounts separately from unexpired sessions",
    async () => {
      await api("GET", "overview", 401);
      await api("GET", "overview", 403, client);
      const response = await api("GET", "overview", 200, owner);
      assert.equal(response.headers["cache-control"], "no-store");
      const stats = response.json();
      assert.deepEqual(stats.accounts, { total: 2, disabled: 0, signedIn: 2, devices: 3 });
      assert.deepEqual(stats.library, { live: 0, vod: 0, episode: 0, radio: 0 });
      assert.ok(stats.cpuPercent >= 0 && stats.memoryBytes > 0 && stats.databaseBytes > 0);
      assert.ok(stats.uptimeSeconds >= 0 && Number.isFinite(Date.parse(stats.sampledAt)));
      assert.ok(stats.storage.totalBytes >= stats.storage.availableBytes);
      assert.doesNotMatch(response.body, /member|owner|password|digest|nuvora-db/);
      await db.query(
        "INSERT INTO sessions(account,digest,expires,access_expires) VALUES($1,$2,now(),now())",
        [user.id, digest(token())],
      );
      assert.deepEqual((await api("GET", "overview", 200, owner)).json().accounts, stats.accounts);
    },
  );
  await t.test(
    "concurrent overview reads share work and tolerate missing storage statistics",
    async () => {
      const missing = dir + "-temporarily-unavailable";
      // Move the disposable home while the process is running so statvfs fails.
      await rename(dir, missing);
      try {
        const [first, parallel] = await Promise.all([
          api("GET", "overview", 200, owner),
          api("GET", "overview", 200, owner),
        ]);
        assert.deepEqual(first.json(), parallel.json());
        assert.equal(first.json().storage, null);
        const next = (await api("GET", "overview", 200, owner)).json();
        assert.notEqual(next.sampledAt, first.json().sampledAt);
        assert.equal(next.accounts.total, 2);
      } finally {
        await rename(missing, dir);
      }
    },
  );
  const policy = `users/${user.id}`;
  await api("GET", "users", 403, client);
  await api("PUT", policy, 403, client, { canImport: true, disabled: false });
  await t.test(
    "pairing codes expire, are single-use, and grant only the issuer account",
    async () => {
      await api("POST", "pairing", 401);
      const pair = async () => (await api("POST", "pairing", 200, client)).json();
      const stale = await pair();
      const fresh = await pair();
      await api("POST", "pairing/redeem", 401, "", stale);
      await api("POST", "pairing/preview", 401, "", stale);
      const preview = await api("POST", "pairing/preview", 200, "", fresh);
      assert.deepEqual(preview.json(), { username: user.username });
      assert.equal(preview.cookies.length, 0);
      await api("POST", "pairing/redeem", 409, owner, fresh);
      await api("POST", "pairing/redeem", 401, "", { ...fresh, username: "other" });
      const accepted = await api("POST", "pairing/redeem", 200, "", {
        ...fresh,
        username: user.username,
      });
      await api("POST", "pairing/preview", 401, "", fresh);
      await api("POST", "pairing/redeem", 401, "", fresh);
      const paired = `nuvora=${accepted.cookies[0]?.value}`;
      assert.equal((await api("GET", "me", 200, paired)).json().id, user.id);
      await api("GET", "users", 403, paired);
      const active = (await api("GET", "devices", 200, paired))
        .json()
        .find((d: { current: boolean }) => d.current);
      const path = `devices/${active.id}`;
      await api("DELETE", path, 404, owner);
      await api("DELETE", path, 204, client);
      await api("GET", "me", 401, paired);
      const expired = await pair();
      await db.query("UPDATE pairing SET expires=now()-interval '1 minute'");
      await api("POST", "pairing/preview", 401, "", expired);
      await api("POST", "pairing/redeem", 401, "", expired);
    },
  );
  await t.test(
    "only the issuing session can inspect and cancel its current pairing code",
    async () => {
      const issue = async () => (await api("POST", "pairing", 200, client)).json();
      const status = async (value: object, cookie = client) =>
        (await api("POST", "pairing/status", 200, cookie, value)).json().remaining;
      const cancel = async (value: object, cookie = client) =>
        (await api("POST", "pairing/cancel", 200, cookie, value)).json();
      const first = await issue();
      for (const action of ["status", "cancel"]) {
        await api("POST", `pairing/${action}`, 401, "", first);
        await api("POST", `pairing/${action}`, 400, client, { code: "invalid" });
      }
      const next = await issue();
      assert.deepEqual(await cancel(first), { cancelled: false });
      assert.equal(await status(first), 0);
      for (const foreign of [owner, second]) {
        assert.equal(await status(next, foreign), 0);
        assert.deepEqual(await cancel(next, foreign), { cancelled: false });
      }
      const remaining = await status(next);
      assert.ok(remaining > 0 && remaining <= 120);
      assert.deepEqual(await cancel({ code: next.code.toLowerCase() }), { cancelled: true });
      assert.deepEqual(await cancel(next), { cancelled: false });
      assert.equal(await status(next), 0);
      await api("POST", "pairing/preview", 401, "", next);
      await api("POST", "pairing/redeem", 401, "", next);
      const expired = await issue();
      await db.query("UPDATE pairing SET expires=now()");
      assert.equal(await status(expired), 0);
      assert.deepEqual(await cancel(expired), { cancelled: false });
    },
  );
  const playlist =
    '#EXTM3U\n#EXTINF:-1 group-title="News" tvg-logo="https://icons.invalid/station",Live station\nhttps://media.invalid/live\n#EXTINF:30,Demo movie\nhttps://media.invalid/demo.mp4?secret=hidden\nftp://bad.test';
  let media = "";
  await t.test(
    "reimport deduplicates, playback stays private, favorites and progress survive conflicts",
    async () => {
      await api("POST", "playlist", 422, client, "file:///test");
      assert.deepEqual((await api("POST", "playlist", 200, client, playlist)).json(), {
        processed: 2,
        skipped: 1,
      });
      const stations = await api("GET", "library?kind=live", 200, client);
      assert.ok(!stations.body.includes("icons.invalid"));
      const logo = `media/${stations.json().items[0].id}/logo`;
      assert.equal(
        (await api("GET", logo, 200, client)).json().provider,
        "https://icons.invalid/station",
      );
      const list = await api("GET", "library?kind=vod&q=movie", 200, client);
      assert.ok(!list.body.includes("secret"));
      const entry = list.json().items[0];
      media = `media/${entry.id}`;
      await api("GET", media, 404, owner);
      assert.deepEqual((await api("GET", media, 200, client)).json(), { seconds: 0, revision: 0 });
      await api("PUT", `${media}/favorite`, 200, client, { favorite: true });
      await api("PUT", `${media}/progress`, 200, client, { seconds: 10, revision: 0 });
      await api("PUT", `${media}/progress`, 409, second, { seconds: 1, revision: 0 });
      await api("POST", "playlist", 200, client, playlist);
      assert.equal((await api("GET", "library", 200, second)).json().items.length, 2);
      assert.equal(
        (await api("GET", "library?kind=favorites", 200, second)).json().items[0].seconds,
        10,
      );
      const stored = await db.query<{ address: string }>("SELECT address FROM media");
      assert.ok(stored.every((row) => !row.address.includes("https")));
    },
  );
  await t.test("version scans expose only this account’s visible movies and episodes", async () => {
    const path = "library/versions?after=";
    await api("GET", path + 0, 401, "");
    await api("GET", `${path}-1`, 400, client);
    const rows = async (after: number, cookie = client) =>
      (await api("GET", path + after, 200, cookie)).json().items;
    assert.deepEqual(await rows(0, owner), []);
    const items = await rows(0);
    assert.deepEqual((await api("GET", path + "0&word=DEMO", 200, client)).json().items, items);
    assert.deepEqual(
      (await api("GET", path + "0&word=absent&providers=tt1234567", 200, client)).json().items,
      [],
    );
    for (const word of ["%25", "_", "!"]) {
      assert.deepEqual((await api("GET", path + "0&word=" + word, 200, client)).json().items, []);
    }
    assert.deepEqual((await api("GET", path + "0&word=Mo%20Mo", 200, client)).json().items, items);
    assert.deepEqual(
      (await api("GET", path + "0&word=absent&providers=demo", 200, client)).json().items,
      [],
    );
    assert.deepEqual(
      (await api("GET", path + "0&word=absent&providers=test,movie", 200, client)).json().items,
      items,
    );
    assert.deepEqual((await api("GET", path + "0&kind=vod", 200, client)).json().items, items);
    assert.deepEqual((await api("GET", path + "0&kind=episode", 200, client)).json().items, []);
    await api("GET", path + "0&kind=live", 400, client);
    assert.ok(items[0].playlist > 0);
    assert.deepEqual(items, [
      {
        playlist: items[0].playlist,
        id: Number(media.split("/")[1]),
        title: "Demo movie",
        category: "",
        duration: 30,
        kind: "vod",
        provider: "",
        name: "Imported files",
        series: null,
        season: null,
        episode: null,
      },
    ]);
    assert.deepEqual(await rows(Number(media.split("/")[1])), []);
  });
  await t.test("imports more than one batch and supports cursor pagination", async () => {
    const batch = Array.from({ length: 501 }, (_, i) => `https://example.invalid/${i}`).join("\n");
    await api("POST", "playlist", 200, client, batch);
    const page = (await api("GET", "library?kind=live", 200, client)).json();
    assert.equal(page.items.length, 50);
    const next = (await api("GET", `library?kind=live&after=${page.next}`, 200, client)).json();
    assert.ok(next.items[0].id > page.next);
  });
  await t.test(
    "home bounds each shelf and orders private resume points by accepted writes",
    async () => {
      await api("GET", "home", 401);
      const empty = { continueWatching: [], favorites: [], recent: [], liveHistory: [] };
      assert.deepEqual((await api("GET", "home", 200, owner)).json(), empty);
      const read = async () => (await api("GET", "home", 200, second)).json();
      const before = await read();
      assert.equal(before.recent.length, 10);
      assert.ok(before.recent[0].id > before.recent[9].id);
      assert.equal(before.continueWatching[0].seconds, 10);
      assert.equal(before.continueWatching[0].duration, 30);
      assert.equal(before.continueWatching[0].revision, 1);
      assert.equal(before.recent[0].duration, null);
      assert.deepEqual(before.favorites, before.continueWatching);
      assert.deepEqual(Object.keys(before.favorites[0]).sort(), [
        "duration",
        "favorite",
        "group",
        "id",
        "kind",
        "revision",
        "seconds",
        "title",
        "watched",
      ]);
      assert.ok(!JSON.stringify(before).includes("secret"));
      const extra = Array.from(
        { length: 12 },
        (_, i) => `#EXTINF:60,Film ${i}\nhttps://media.invalid/home-${i}.mp4`,
      ).join("\n");
      await api("POST", "playlist", 200, client, extra);
      const films = (await api("GET", "library?kind=vod&q=film", 200, client)).json().items;
      assert.equal(films.length, 12);
      assert.equal(films[0].duration, 60);
      await api("POST", "playlist", 200, client, extra.replaceAll("EXTINF:60", "EXTINF:75"));
      assert.equal((await read()).recent[0].duration, 75);
      for (const film of films.toReversed()) {
        await api("PUT", `media/${film.id}/favorite`, 200, client, { favorite: true });
        await api("PUT", `media/${film.id}/progress`, 200, client, { seconds: 5, revision: 0 });
      }
      await api("PUT", `media/${films[1].id}/progress`, 409, second, { seconds: 10, revision: 0 });
      const rows = await read();
      assert.equal(rows.continueWatching.length, 10);
      assert.equal(rows.favorites.length, 10);
      assert.equal(rows.continueWatching[0].id, films[0].id);
      assert.equal(rows.favorites[0].id, films[11].id);
      await api("PUT", `media/${films[0].id}/progress`, 200, client, { seconds: 0, revision: 1 });
      assert.equal((await read()).continueWatching[0].id, films[1].id);
      assert.deepEqual((await api("GET", "home", 200, owner)).json(), empty);
      await db.query("DELETE FROM media WHERE owner=$1 AND id=ANY($2::int[])", [
        user.id,
        films.map((film: { id: number }) => film.id),
      ]);
    },
  );
  await t.test(
    "viewers can capture live channels without opt-in and lose access when the playlist is disabled",
    async () => {
      const data =
        '#EXTINF:-1 nuvora-connections="1",Live\nhttps://rec.invalid/live/a.m3u8\n#EXTINF:-1 nuvora-record="false",Second\nhttps://rec.invalid/live/b.m3u8';
      const stage = async (text: string) =>
        (await api("POST", "playlist-uploads", 200, client, text)).json().upload;
      const id = (
        await api("POST", "playlists", 200, client, { name: "Recorder", upload: await stage(data) })
      ).json().id;
      const [a, b] = (await api("GET", `library?playlist=${id}`, 200, client)).json().items;
      const url = `media/${a.id}/capture`;
      const replay = `media/${a.id}/recording-playback`;
      assert.equal((await api("GET", url, 200, second)).json().allowed, true);
      await api("POST", url, 404, owner);
      assert.equal((await api("GET", `media/${b.id}/capture`, 200, client)).json().allowed, true);
      const slot = (await api("POST", url, 201, client)).json();
      assert.equal(slot.recordable, true);
      await api("POST", `media/${b.id}/playback`, 409, second);
      const saved = (await api("POST", replay, 201, second)).json();
      assert.deepEqual(Object.keys(saved), ["playbackId"]);
      await api("PUT", `playback/${slot.playbackId}`, 204, client);
      await api("PUT", `playback/${saved.playbackId}`, 204, second);
      await api("DELETE", `playback/${saved.playbackId}`, 204, second);
      await api("PUT", `playlists/${id}`, 200, client, {
        revision: 1,
        name: "Recorder",
        enabled: false,
      });
      await api("PUT", `playback/${slot.playbackId}`, 404, client);
      await api("DELETE", `playback/${slot.playbackId}`, 204, client);
      await api("DELETE", `playlists/${id}`, 200, client, { revision: 2 });
    },
  );
  await t.test("provider capacity spans sessions and survives a playlist replacement", async () => {
    const data =
      '#EXTINF:-1 nuvora-connections="1",A\nhttps://pair.invalid/a\n#EXTINF:-1,B\nhttps://pair.invalid/b\nhttps://other.invalid/c';
    const stage = async (text: string) =>
      (await api("POST", "playlist-uploads", 200, client, text)).json().upload;
    const id = (
      await api("POST", "playlists", 200, client, { name: "Provider", upload: await stage(data) })
    ).json().id;
    const [a, b, c] = (await api("GET", `library?playlist=${id}`, 200, client)).json().items;
    const play = (item: { id: number }, cookie: string, expected = 201) =>
      api("POST", `media/${item.id}/playback`, expected, cookie);
    const first = (await play(a, client)).json();
    assert.equal(first.connections, 1);
    const independent = (
      await api("POST", "playlists", 200, client, {
        name: "Independent",
        upload: await stage(data.split("\n").slice(0, 2).join("\n")),
      })
    ).json().id;
    const chosen = (
      await api("POST", `media/${a.id}/playback?playlist=${independent}`, 201, second)
    ).json();
    assert.ok(chosen.capacityKey && chosen.capacityKey !== first.capacityKey);
    await api("DELETE", `playback/${chosen.playbackId}`, 204, second);
    await api("POST", `media/${b.id}/playback?playlist=${independent}`, 404, second);
    await api("DELETE", `playlists/${independent}`, 200, client, { revision: 1 });
    await api("PUT", `playlists/${id}`, 200, client, {
      revision: 1,
      upload: await stage(data.replace('"1"', '"2"')),
    });
    assert.doesNotMatch((await play(b, second, 409)).body, /pair.invalid/);
    const other = (await play(c, second)).json();
    await api("DELETE", `playback/${other.playbackId}`, 204, second);
    await api("DELETE", `playback/${first.playbackId}`, 204, client);
    const one = (await play(b, second)).json();
    const two = (await play(a, client)).json();
    await play(b, second, 409);
    await api("DELETE", `playback/${one.playbackId}`, 204, second);
    await api("DELETE", `playback/${two.playbackId}`, 204, client);
    await api("DELETE", `playlists/${id}`, 200, client, { revision: 2 });
  });
  await t.test(
    "episode handoffs recheck order and watched state shares progress revisions across devices",
    async () => {
      const make = async (name: string, content: string) => {
        const upload = (await api("POST", "playlist-uploads", 200, client, content)).json().upload;
        return (await api("POST", "playlists", 200, client, { name, upload })).json().id;
      };
      const episode = (s: number, e: number, series = "42", host = "media") =>
        `#EXTINF:30 series-id="${series}" season="${s}" episode="${e}",Part ${e}\nhttps://${host}.invalid/series/private/${series}/${s}/${e}.mp4`;
      const a = await make(
        "One",
        [episode(1, 10), episode(1, 2), episode(1, 4, "other"), episode(1, 6, "42", "other")].join(
          "\n",
        ),
      );
      const b = await make("Two", episode(2, 1));
      const library = async () =>
        (await api("GET", `library?playlist=${a}`, 200, second)).json().items;
      const [ten, two] = await library();
      const versions = (
        await api("GET", `library/versions?after=${ten.id - 1}`, 200, second)
      ).json().items;
      assert.equal(versions.length, 5);
      assert.ok(versions[0].series);
      assert.equal(versions[0].series, versions[1].series);
      assert.equal(versions[0].series, versions[4].series);
      assert.notEqual(versions[0].series, versions[2].series);
      assert.notEqual(versions[0].series, versions[3].series);
      assert.ok(!JSON.stringify(versions).includes("media.invalid"));
      assert.deepEqual(
        (await api("GET", `library/versions?after=${ten.id - 1}`, 200, owner)).json().items,
        [],
      );
      const path = `media/${ten.id}`;
      const start = { title: ten.title, playlist: a };
      const episodes = `${path}/episodes?playlist=${a}&after=`;
      assert.deepEqual((await api("GET", episodes + "0", 200, owner)).json().items, []);
      const available = (await api("GET", episodes + "0", 200, client)).json().items;
      assert.deepEqual(
        available.map((row: { episode: number }) => row.episode),
        [2, 10, 1],
      );
      assert.deepEqual(
        (await api("GET", episodes + "100010", 200, client)).json().items,
        available.slice(2),
      );
      await api("POST", `${path}/episode-playback`, 404, owner, start);
      await api("POST", `${path}/episode-playback`, 412, client, { ...start, playlist: b });
      await api("POST", `${path}/episode-playback`, 412, client, { ...start, title: "Old" });
      const play = (await api("POST", `${path}/episode-playback`, 201, client, start)).json();
      assert.equal(play.navigation.previous.id, two.id);
      assert.equal(play.navigation.next.playlist, b);
      assert.ok(!JSON.stringify(play.navigation).includes("private"));
      await api("DELETE", `playback/${play.playbackId}`, 204, client);
      const next = play.navigation.next;
      const handoff = {
        title: next.title,
        playlist: b,
        from: { playlist: a, id: ten.id, direction: "next" },
      };
      const endpoint = `media/${next.id}/episode-playback`;
      const last = (await api("POST", endpoint, 201, client, handoff)).json();
      assert.equal(last.navigation.next, null);
      assert.equal(last.navigation.previous.id, ten.id);
      await api("DELETE", `playback/${last.playbackId}`, 204, client);
      await api("PUT", `${path}/progress`, 409, owner, { revision: 0, seconds: 0, watched: true });
      await api("PUT", `${path}/progress`, 400, client, { revision: 0, seconds: 9, watched: true });
      await api("PUT", `${path}/progress`, 200, client, { revision: 0, seconds: 9 });
      const partial = (await api("GET", episodes + "0", 200, second)).json().items[1];
      assert.equal(partial.seconds, 9);
      assert.equal(partial.duration, 30);
      assert.equal(partial.watched, false);
      await api("PUT", `${path}/progress`, 200, second, { revision: 1, seconds: 0, watched: true });
      assert.equal((await api("GET", episodes + "0", 200, client)).json().items[1].watched, true);
      await api("PUT", `${path}/progress`, 409, client, { revision: 1, seconds: 12 });
      assert.equal((await library())[0].watched, true);
      const replay = (await api("POST", `${path}/episode-playback`, 201, client, start)).json();
      assert.equal(replay.seconds, 0);
      assert.equal(replay.watched, true);
      await api("DELETE", `playback/${replay.playbackId}`, 204, client);
      await api("PUT", `${path}/progress`, 200, client, {
        revision: 2,
        seconds: 0,
        watched: false,
      });
      assert.equal((await library())[0].watched, false);
      const mid = await make("Changed", episode(1, 11));
      await api("POST", endpoint, 412, client, handoff);
      await api("DELETE", `playlists/${mid}`, 200, client, { revision: 1 });
      await api("PUT", `playlists/${a}`, 200, client, { revision: 1, name: "One", enabled: false });
      await api("POST", endpoint, 412, client, handoff);
      await api("DELETE", `playlists/${a}`, 200, client, { revision: 2 });
      await api("DELETE", `playlists/${b}`, 200, client, { revision: 1 });
    },
  );
  await t.test(
    "named refresh is isolated, versioned and preserves shared viewing data",
    async () => {
      const source = (name: string) =>
        `#EXTINF:60,${name}\nhttps://media.invalid/unique.mp4?token=private`;
      const upload = async (data: string) =>
        (await api("POST", "playlist-uploads", 200, client, data)).json().upload;
      const pending = await upload(source("First"));
      await api("POST", "playlists", 409, owner, { name: "Other", upload: pending });
      const first = (
        await api("POST", "playlists", 200, client, { name: "First", upload: pending })
      ).json();
      await api("POST", "playlists", 409, client, { name: "Duplicate", upload: pending });
      const path = `playlists/${first.id}`;
      const read = async () => (await api("GET", "library?q=First", 200, client)).json().items;
      const item = (await read())[0];
      const url = `media/${item.id}`;
      await api("PUT", `${url}/favorite`, 200, client, { favorite: true });
      await api("PUT", `${url}/progress`, 200, client, { seconds: 14, revision: 0 });
      await api("POST", "playlist-uploads", 422, client, "#EXTM3U\n#EXT-X-VERSION:3");
      await api("PUT", path, 409, owner, { name: "changed", revision: 1, enabled: false });
      await api("PUT", path, 200, client, { name: "News", revision: 1, enabled: false });
      assert.equal((await read()).length, 0);
      assert.doesNotMatch((await api("GET", "home", 200, client)).body, /First/);
      await api("POST", `${url}/playback`, 404, client);
      await api("PUT", `${url}/favorite`, 404, client, { favorite: false });
      const second = (
        await api("POST", "playlists", 200, client, {
          name: "Second",
          upload: await upload(source("Second")),
        })
      ).json();
      await api("GET", "library?playlist=0", 400, client);
      const scoped = async (id: number, account = client, extra = "") =>
        (await api("GET", `library?playlist=${id}${extra}`, 200, account)).json().items;
      assert.deepEqual(await scoped(first.id), []);
      assert.deepEqual(await scoped(second.id, owner), []);
      const shared = (await api("GET", "library?q=Second", 200, client)).json().items[0];
      assert.equal(shared.id, item.id);
      assert.equal(shared.seconds, 14);
      assert.equal(shared.favorite, true);
      const refresh = await upload(`${source("Changed")}\nhttps://media.invalid/new.mp4`);
      await api("PUT", path, 409, client, { revision: 1, upload: refresh });
      await api("PUT", path, 200, client, { revision: 2, upload: refresh });
      const rows = await api("GET", "playlists", 200, client);
      assert.doesNotMatch(rows.body, /private|media.invalid|upload/);
      const current = rows.json().find((r: { id: number }) => r.id === first.id);
      assert.equal(current.name, "News");
      assert.equal(current.entries, 2);
      assert.equal(current.enabled, false);
      assert.notEqual(current.handle, first.handle);
      await api("PUT", path, 200, client, { name: "News", revision: 3, enabled: true });
      assert.equal(
        (await api("GET", "library?q=Changed", 200, client)).json().items[0].seconds,
        14,
      );
      const onlySecond = await scoped(second.id, client, "&kind=favorites&q=second");
      assert.deepEqual(onlySecond, [shared]);
      assert.doesNotMatch(JSON.stringify(onlySecond), /private|media.invalid/);
      assert.deepEqual(await scoped(second.id, client, `&after=${shared.id}`), []);
      assert.equal((await scoped(first.id)).length, 2);
      // Removing a neighbour should leave the unchanged shared media row untouched.
      const version = async () =>
        db.query("SELECT xmin::text AS version FROM media WHERE id=$1", [item.id]);
      const before = await version();
      await api("PUT", path, 200, client, { revision: 4, upload: await upload(source("Changed")) });
      assert.deepEqual(await version(), before);
      assert.equal((await api("GET", "library?q=new", 200, client)).json().items.length, 0);
      await api("DELETE", path, 409, client, { revision: 4 });
      await api("DELETE", path, 200, client, { revision: 5 });
      assert.equal(
        (await api("GET", "library?q=Second", 200, client)).json().items[0].favorite,
        true,
      );
      await api("DELETE", `playlists/${second.id}`, 200, client, { revision: 1 });
      await api("GET", url, 404, client);
      assert.deepEqual(await db.query("SELECT upload FROM playlist_stage"), []);
    },
  );

  await t.test("playlist order is atomic, account-scoped and independent of content", async () => {
    const path = "playlists/order";
    const read = async () => (await api("GET", "playlists", 200, second)).json();
    const add = async (name: string) => {
      const source = `#EXTINF:30,${name}\nhttps://media.invalid/demo.mp4?secret=hidden`;
      const upload = (await api("POST", "playlist-uploads", 200, client, source)).json().upload;
      return (await api("POST", "playlists", 200, client, { name, upload })).json().id;
    };
    const quick = (await read())[0].id;
    const a = await add("A"),
      b = await add("B");
    await api("PUT", `playlists/${b}`, 200, client, { name: "B", revision: 1, enabled: false });
    const before = await read();
    const expected = [b, a, quick];
    assert.deepEqual(
      before.map((row: { id: number }) => row.id),
      expected,
    );
    const home = (await api("GET", "home", 200, client)).json();
    const order = [quick, b, a];
    const payload = { expected, order };
    await api("PUT", path, 401, "", payload);
    await api("PUT", path, 409, owner, payload);
    await api("PUT", path, 409, client, { expected: [b, a], order: [a, b] });
    for (const invalid of [
      { expected, order: [quick, a] },
      { expected, order: [quick, a, a] },
      { expected, order: [quick, b, 2147483647] },
      { expected: [quick, quick], order: [quick, quick] },
      { expected, order: [quick, String(b), a] },
      { expected, order: [quick, b, 0] },
      { expected, order, owner: user.id },
    ])
      await api("PUT", path, 400, client, invalid);
    const ids = Array.from({ length: 10_000 }, (_, i) => i + 1);
    await api("PUT", path, 409, client, { expected: ids, order: ids });
    await api("PUT", path, 400, client, { expected: ids, order: [...ids, 10_001] });
    assert.deepEqual(await read(), before);

    const competing = [order, [a, quick, b]];
    const results = await Promise.all(
      competing.map((order, i) =>
        app.inject({
          method: "PUT",
          url: `/api/${path}`,
          headers: { cookie: i === 0 ? client : second, "x-nuvora": "1" },
          payload: { expected, order },
        }),
      ),
    );
    assert.deepEqual(results.map((r) => r.statusCode).sort(), [200, 409]);
    const winner = results.findIndex((r) => r.statusCode === 200);
    const accepted = competing[winner];
    assert.ok(accepted);
    assert.deepEqual(results[winner]?.json(), { order: accepted });
    await api("PUT", path, 409, second, payload);
    assert.deepEqual(
      await read(),
      accepted.map((id) => before.find((row: { id: number }) => row.id === id)),
    );
    assert.deepEqual((await api("GET", "home", 200, second)).json(), home);
    const c = await add("C");
    assert.deepEqual(
      (await read()).map((row: { id: number }) => row.id),
      [c, ...accepted],
    );
    await api("PUT", path, 409, client, { expected: accepted, order });
    await api("DELETE", `playlists/${c}`, 200, client, { revision: 1 });
    await api("DELETE", `playlists/${a}`, 200, client, { revision: 1 });
    await api("DELETE", `playlists/${b}`, 200, client, { revision: 2 });
    await api("POST", "playlist", 200, client, playlist);
    assert.deepEqual(
      (await read()).map((row: { id: number }) => row.id),
      [quick],
    );
  });

  await t.test(
    "channel names and numbers are private, searchable, unique and independent of refresh",
    async () => {
      const source =
        '#EXTINF:-1 tvg-id="tv" group-title="News",Station\nhttps://media.invalid/channel-1\n#EXTINF:-1,Other\nhttps://media.invalid/channel-2';
      const stage = async (data: string) =>
        (await api("POST", "playlist-uploads", 200, client, data)).json().upload;
      const list = (
        await api("POST", "playlists", 200, client, { name: "TV", upload: await stage(source) })
      ).json().id;
      const guide = async () =>
        (await api("GET", `guide?start=0&playlist=${list}`, 200, second)).json().items;
      const [first, other] = await guide();
      const path = `media/${first.id}/channel`;
      const read = async () => (await api("GET", path, 200, second)).json();
      const update = { name: "Nord & Süd", number: 718, revision: 0, playlist: list };
      assert.deepEqual(await read(), {
        original: "Station",
        name: null,
        number: null,
        revision: 0,
      });
      await api("GET", path, 401);
      await api("GET", path, 404, owner);
      await api("PUT", path, 404, owner, update);
      await api("PUT", `${media}/channel`, 404, client, { ...update, playlist: undefined });
      for (const bad of [
        { number: 0 },
        { number: 1000000 },
        { number: 1.5 },
        { name: "  " },
        { name: "Bad\nLine" },
        { name: "X".repeat(81) },
        { revision: -1 },
        { owner: user.id },
      ])
        await api("PUT", path, 400, client, { ...update, ...bad });
      const results = await Promise.all(
        [client, second].map((cookie) =>
          app.inject({
            method: "PUT",
            url: `/api/${path}`,
            headers: { cookie, "x-nuvora": "1" },
            payload: update,
          }),
        ),
      );
      assert.deepEqual(results.map((r) => r.statusCode).sort(), [204, 409]);
      await api("PUT", `media/${other.id}/channel`, 409, client, update);
      const title = "718 · Nord & Süd";
      const tune = async (extra = "", cookie = second) =>
        (await api("GET", `guide/number?number=718${extra}`, 200, cookie)).json().items;
      await api("GET", "guide/number?number=718", 401);
      for (const bad of ["0", "1000000", "1.5", "x", "718&after=1", "718&owner=1"])
        await api("GET", `guide/number?number=${bad}`, 400, client);
      assert.deepEqual(await tune("", owner), []);
      assert.deepEqual(await tune("&favorites=true"), []);
      assert.deepEqual(await tune("&group=Sport"), []);
      assert.deepEqual(await tune("&customGroup=2147483647"), []);
      assert.deepEqual(await tune("&playlist=2147483647"), []);
      assert.deepEqual((await api("GET", "guide/number?number=71", 200, client)).json().items, []);
      const infoPath = `guide/channel?media=${first.id}&start=0`;
      const info = async (extra = "", cookie = second) =>
        (await api("GET", infoPath + extra, 200, cookie)).json().items;
      await api("GET", infoPath, 401);
      await api("GET", `${infoPath}&after=1`, 400, client);
      await api("GET", "guide/channel?media=0&start=0", 400, client);
      assert.deepEqual(await info("", owner), []);
      for (const extra of [
        "&favorites=true",
        "&group=Sport",
        "&customGroup=2147483647",
        "&playlist=2147483647",
      ])
        assert.deepEqual(await info(extra), []);
      const match = await tune(`&playlist=${list}&group=News`);
      assert.deepEqual(await info(`&playlist=${list}&group=News`), match);
      assert.equal(match.length, 1);
      assert.equal(match[0].id, first.id);
      assert.equal(match[0].title, title);
      assert.equal(match[0].url, undefined);
      await api("POST", "guide/hidden", 204, client, { media: first.id });
      assert.deepEqual(await tune(), []);
      assert.deepEqual(await info(), []);
      const [hidden] = (await api("GET", "guide/hidden", 200, client)).json().items;
      await api("DELETE", `guide/hidden/${hidden.id}`, 204, client);
      assert.deepEqual((await guide())[0], { ...first, title });
      assert.equal(
        (await api("GET", "home", 200, client))
          .json()
          .recent.find((r: { id: number }) => r.id === first.id).title,
        title,
      );
      for (const query of ["Station", "718", "Nord%20News", `S%C3%BCd&playlist=${list}`]) {
        const matches = (await api("GET", `library?q=${query}`, 200, client)).json().items;
        assert.equal(matches.find((r: { id: number }) => r.id === first.id).title, title);
      }
      await api("PUT", `playlists/${list}`, 200, client, {
        revision: 1,
        upload: await stage(source.replace("Station", "Regional")),
      });
      assert.deepEqual(await read(), {
        original: "Regional",
        name: update.name,
        number: 718,
        revision: 1,
      });
      assert.equal((await guide())[0].title, title);
      await api("PUT", path, 204, client, { ...update, name: null, revision: 1 });
      assert.equal((await guide())[0].title, "718 · Regional");
      await api("PUT", path, 204, client, { name: null, number: null, revision: 2 });
      assert.deepEqual(await read(), {
        original: "Regional",
        name: null,
        number: null,
        revision: 3,
      });
      assert.equal((await guide())[0].title, "Regional");
      assert.deepEqual(await tune(), []);
      await api("PUT", path, 409, client, update);
      await api("PUT", `media/${other.id}/channel`, 204, client, update);
      assert.equal((await tune())[0].id, other.id);
      await api("DELETE", `playlists/${list}`, 200, client, { revision: 2 });
      await api("GET", path, 404, client);
    },
  );

  await t.test(
    "personal channel groups validate names, ownership, limits and revisions",
    async () => {
      const path = "channel-groups";
      const name = "Evening TV";
      const channel = (await api("GET", "guide?start=0", 200, client)).json().items[0].id;
      const movie = Number(media.split("/")[1]);
      await api("GET", path, 401);
      await api("POST", path, 401, "", { name });
      for (const invalid of [
        { name: " " },
        { name: "Bad!" },
        { name: "a".repeat(49) },
        { name, media: 0 },
        { name, owner: user.id },
      ])
        await api("POST", path, 400, client, invalid);
      await api("GET", `${path}?media=-1`, 400, client);
      await api("GET", "guide?start=0&customGroup=0", 400, client);
      await api("GET", "guide/search?q=xx&customGroup=0", 400, client);
      await api("GET", "guide/groups?customGroup=1", 400, client);
      await api("POST", path, 409, client, { name, media: movie });
      await api("POST", path, 409, owner, { name, media: channel });
      assert.deepEqual((await api("GET", path, 200, client)).json(), { groups: [] });
      const { id } = (await api("POST", path, 200, client, { name: " Evening TV " })).json();
      const group = `${path}/${id}`;
      const member = `${group}/members/${channel}`;
      await api("POST", path, 409, client, { name });
      const other = (await api("POST", path, 200, client, { name: name.toLowerCase() })).json().id;
      assert.deepEqual((await api("GET", path, 200, second)).json().groups, [
        { id, name, revision: 1, member: false },
        { id: other, name: name.toLowerCase(), revision: 1, member: false },
      ]);
      await api("PUT", group, 409, client, { name: name.toLowerCase(), revision: 1 });
      await api("PUT", group, 400, client, { name: " ", revision: 1 });
      await api("PUT", member, 400, client, { revision: 1, member: "true" });
      await api("PUT", `${group}/members/${movie}`, 409, client, { revision: 1, member: true });
      assert.deepEqual((await api("GET", path, 200, owner)).json(), { groups: [] });
      const foreign = (await api("POST", path, 200, owner, { name })).json().id;
      await api("PUT", group, 409, owner, { name: "Other", revision: 1 });
      await api("PUT", member, 409, owner, { revision: 1, member: true });
      await api("DELETE", group, 409, owner, { revision: 1 });
      const edits = await Promise.all(
        [client, second].map((cookie) =>
          app.inject({
            method: "PUT",
            url: `/api/${member}`,
            headers: { cookie, "x-nuvora": "1" },
            payload: { revision: 1, member: true },
          }),
        ),
      );
      assert.deepEqual(edits.map((r) => r.statusCode).sort(), [204, 409]);
      await api("DELETE", group, 409, client, { revision: 1 });
      await api("PUT", group, 409, client, { name, revision: 1 });
      await api("PUT", group, 204, client, { name: " Renamed ", revision: 2 });
      assert.deepEqual(
        (await api("GET", `${path}?media=${channel}`, 200, second)).json().groups[0],
        { id, name: "Renamed", revision: 3, member: true },
      );
      assert.equal((await api("GET", path, 200, client)).json().groups[0].member, false);
      await api("PUT", member, 204, client, { revision: 3, member: false });
      await api("PUT", member, 204, second, { revision: 4, member: true });
      await api("DELETE", group, 204, client, { revision: 5 });
      assert.deepEqual(
        await db.query("SELECT * FROM channel_group_members WHERE group_id=$1", [id]),
        [],
      );
      await api("DELETE", `${path}/${foreign}`, 204, owner, { revision: 1 });
      await db.query(
        "INSERT INTO channel_groups(owner,name) SELECT $1,'Group '||n FROM generate_series(1,98) n",
        [user.id],
      );
      await api("POST", path, 200, client, { name });
      await api("POST", path, 409, client, { name: "Overflow" });
      assert.equal((await api("GET", path, 200, client)).json().groups.length, 100);
      await db.query("DELETE FROM channel_groups WHERE owner=$1", [user.id]);
    },
  );

  await t.test(
    "channel logos are private, bounded and versioned independently of refresh",
    async () => {
      const address = "https://images.invalid/a.png?token=private";
      const upload = async (link: string) =>
        (
          await api(
            "POST",
            "playlist-uploads",
            200,
            client,
            `#EXTINF:-1 tvg-logo="${link}",Local station\nhttps://media.invalid/live/logo`,
          )
        ).json().upload;
      const pending = await upload(address);
      assert.ok(
        !JSON.stringify(
          await db.query("SELECT metadata FROM playlist_stage WHERE upload=$1", [pending]),
        ).includes("private"),
      );
      const playlist = (
        await api("POST", "playlists", 200, client, { name: "Artwork", upload: pending })
      ).json().id;
      const guide = async () =>
        (await api("GET", `guide?start=0&playlist=${playlist}`, 200, client)).json().items[0];
      const item = await guide();
      const id = item.id,
        path = `media/${id}/logo`;
      const read = async () => (await api("GET", path, 200, second)).json();
      const pixels = Buffer.alloc(24576, 123).toString("base64");
      const body = { pixels, revision: 0, playlist };
      await api("GET", path, 401);
      await api("GET", path, 404, owner);
      await api("PUT", path, 404, owner, body);
      await api("PUT", path, 404, client, { ...body, playlist: 2147483647 });
      await api("PUT", path, 400, client, { ...body, pixels: "x" });
      await api("PUT", path, 400, client, { ...body, pixels: "!".repeat(32768) });
      await api("PUT", path, 400, client, { ...body, pixels: pixels.repeat(2) });
      await api("PUT", path, 413, client, { ...body, pixels: pixels.repeat(3) });
      assert.deepEqual(await read(), { pixels: null, revision: 0, provider: address });
      await api("PUT", path, 204, client, body);
      await api("PUT", path, 409, second, body);
      assert.deepEqual(await read(), { pixels, revision: 1, provider: address });
      const saved = await guide();
      assert.deepEqual(saved, { ...item, logoVersion: 1 });
      const batch = async (cookie: string) =>
        (await api("POST", "channel-logos", 200, cookie, { ids: [id], playlist })).json().items;
      assert.deepEqual(await batch(owner), []);
      assert.deepEqual(await batch(second), [{ id, revision: 1, pixels }]);
      await api("POST", "channel-logos", 400, client, { ids: Array(51).fill(id) });
      const next = `${address}2`;
      await api("PUT", `playlists/${playlist}`, 200, client, {
        revision: 1,
        upload: await upload(next),
      });
      assert.deepEqual(await read(), { pixels, revision: 1, provider: next });
      await api("PUT", path, 204, client, { pixels: null, revision: 1 });
      assert.deepEqual(await read(), { pixels: null, revision: 2, provider: next });
      assert.deepEqual(await batch(client), []);
      assert.deepEqual(await guide(), item);
      await api("PUT", path, 409, client, body);
      await api("DELETE", `playlists/${playlist}`, 200, client, { revision: 2 });
      assert.deepEqual(await db.query("SELECT * FROM channel_logos WHERE media=$1", [id]), []);
    },
  );

  await t.test(
    "manual channel moves preserve filtered paging, identity and legacy guide order",
    async () => {
      const data = (count: number) =>
        Array.from(
          { length: count },
          (_, i) =>
            `#EXTINF:-1 tvg-id="c${i}" group-title="${i % 2 ? "West" : "East"}",Local ${i}\nhttps://media.invalid/order/${i}`,
        ).join("\n");
      const stage = async (count: number) =>
        (await api("POST", "playlist-uploads", 200, client, data(count))).json().upload;
      const playlist = (
        await api("POST", "playlists", 200, client, { name: "Regions", upload: await stage(55) })
      ).json().id;
      const path = `guide?start=0&playlist=${playlist}`;
      const guide = async (suffix = "") =>
        (await api("GET", `${path}&ordered=true${suffix}`, 200, second)).json();
      const library = async (suffix = "") =>
        (await api("GET", `library?playlist=${playlist}&kind=live${suffix}`, 200, client)).json();
      const slot = (item: { id: number; channelPosition: number }) => ({
        id: item.id,
        position: item.channelPosition,
      });
      const original = await library();
      const counts = await guide("&totals=true&group=East");
      assert.equal(counts.total, 28);
      assert.equal((await guide(`&totals=true&group=East&after=${counts.next}`)).preceding, 12);
      const remaining = await library(`&after=${original.next}`);
      const first = slot(original.items[0]),
        last = slot(remaining.items.at(-1));
      const move = { source: last, target: first, playlist };
      await api("PUT", "guide/order", 401, "", move);
      await api("PUT", "guide/order", 409, owner, move);
      await api("PUT", "guide/order", 409, client, { ...move, playlist: 2147483647 });
      await api("PUT", "guide/order", 400, client, { ...move, owner: user.id });
      await api("PUT", "guide/order", 400, client, { ...move, source: first });
      await api("PUT", "guide/order", 400, client, { ...move, source: { ...last, position: 0 } });
      await api("GET", `${path}&ordered=true&anchor=1&after=5`, 400, client);
      for (const entry of [first, last])
        await api("PUT", `media/${entry.id}/favorite`, 200, client, { favorite: true });
      const attempts = await Promise.all(
        [client, second].map((cookie) =>
          app.inject({
            method: "PUT",
            url: "/api/guide/order",
            headers: { cookie, "x-nuvora": "1" },
            payload: move,
          }),
        ),
      );
      assert.deepEqual(attempts.map((r) => r.statusCode).sort(), [204, 409]);
      const moved = await guide("&totals=true");
      assert.equal(moved.total, 55);
      assert.equal((await guide(`&after=${moved.next}&totals=true`)).preceding, 12);
      assert.equal(moved.items[0].id, last.id);
      assert.equal(moved.items[0].channelPosition, first.position);
      assert.equal(moved.items[1].id, first.id);
      assert.equal(moved.next, moved.items[11].channelPosition);
      const secondPage = await guide(`&after=${moved.next}`);
      assert.equal(secondPage.previous, 0);
      assert.equal(secondPage.items[0].id, original.items[11].id);
      const filtered = await guide("&group=East&favorites=true");
      assert.deepEqual(
        filtered.items.map((row: { id: number }) => row.id),
        [last.id, first.id],
      );
      assert.equal((await guide(`&anchor=${first.id}`)).items[0].id, first.id);
      const legacy = (await api("GET", path, 200, client)).json();
      assert.equal(legacy.items[0].id, first.id);
      assert.equal((await library()).items[0].id, last.id);
      const start = await library();
      assert.equal((await library(`&after=${start.next}`)).items[0].id, original.items[49].id);
      await api("PUT", `playlists/${playlist}`, 200, client, {
        revision: 1,
        upload: await stage(56),
      });
      const refreshed = await guide();
      assert.equal(refreshed.items[0].id, last.id);
      const undo = { source: slot(refreshed.items[0]), target: slot(refreshed.items[1]) };
      await api("POST", "guide/hidden", 204, client, { media: first.id });
      await api("PUT", "guide/order", 409, client, undo);
      const [hidden] = (await api("GET", "guide/hidden", 200, client)).json().items;
      await api("DELETE", `guide/hidden/${hidden.id}`, 204, client);
      await api("PUT", "guide/order", 204, second, undo);
      assert.equal((await guide()).items[0].id, first.id);
      await api("DELETE", `playlists/${playlist}`, 200, client, { revision: 2 });
      await api("PUT", "guide/order", 409, client, move);
    },
  );

  await t.test(
    "hidden live channels and provider groups survive refresh and restore independently",
    async () => {
      const source = (count: number) =>
        Array.from(
          { length: count },
          (_, i) =>
            `#EXTINF:-1 tvg-id="c${i}" group-title="Coast",Coastal ${i}\nhttps://media.invalid/coast/${i}`,
        ).join("\n");
      const stage = async (count: number) =>
        (await api("POST", "playlist-uploads", 200, client, source(count))).json().upload;
      const playlist = (
        await api("POST", "playlists", 200, client, { name: "TV", upload: await stage(52) })
      ).json().id;
      const path = "guide/hidden";
      const hidden = async (suffix = "") => (await api("GET", path + suffix, 200, second)).json();
      const page = async () =>
        (await api("GET", `guide?start=0&playlist=${playlist}`, 200, second)).json().items;
      const [first, other] = await page();
      const request = { media: first.id, playlist };
      await api("GET", path, 401);
      await api("GET", `${path}?before=0`, 400, client);
      await api("POST", path, 400, client, { ...request, owner: user.id });
      await api("POST", path, 404, owner, request);
      await api("POST", path, 409, client, { ...request, group: "Moved" });
      await api("PUT", `media/${first.id}/favorite`, 200, client, { favorite: true });
      await api("POST", path, 204, client, request);
      await api("POST", path, 409, second, request);
      const [entry] = (await hidden()).items;
      assert.deepEqual(entry, { id: entry.id, media: first.id, name: first.title });
      assert.deepEqual((await api("GET", path, 200, owner)).json().items, []);
      await api("DELETE", `${path}/${entry.id}`, 404, owner);
      assert.equal((await page())[0].id, other.id);
      const total = async (cookie: string) =>
        (
          await api(
            "GET",
            `guide?ordered=true&totals=true&start=0&playlist=${playlist}`,
            200,
            cookie,
          )
        ).json().total;
      assert.equal(await total(client), 51);
      assert.equal(await total(owner), 0);
      await api("POST", path, 204, second, { media: other.id, group: "Coast" });
      await api("PUT", `playlists/${playlist}`, 200, client, {
        revision: 1,
        upload: await stage(53),
      });
      assert.deepEqual(await page(), []);
      assert.equal(await total(client), 0);
      assert.deepEqual((await api("GET", "library?q=Coastal", 200, client)).json().items, []);
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${playlist}`, 200, client)).json().groups,
        [],
      );
      const shelves = (await api("GET", "home", 200, client)).json();
      for (const rows of [shelves.recent, shelves.favorites])
        assert.ok(rows.every((r: { title: string }) => !r.title.startsWith("Coastal")));
      const [group] = (await hidden()).items;
      assert.equal(group.media, null);
      assert.equal(group.name, "Coast");
      const restored = await Promise.all(
        [client, second].map((cookie) =>
          app.inject({
            method: "DELETE",
            url: `/api/${path}/${group.id}`,
            headers: { cookie, "x-nuvora": "1" },
          }),
        ),
      );
      assert.deepEqual(restored.map((r) => r.statusCode).sort(), [204, 404]);
      assert.equal((await page())[0].id, other.id);
      assert.equal(await total(client), 52);
      await api("DELETE", `${path}/${entry.id}`, 204, client);
      assert.equal((await page())[0].favorite, true);
      const titles = (await api("GET", `library?playlist=${playlist}`, 200, client)).json().items;
      for (const row of titles) await api("POST", path, 204, client, { media: row.id });
      await api("DELETE", `${path}/${entry.id}`, 404, second);
      await api("POST", path, 204, client, { media: (await page())[0].id });
      const result = await hidden();
      assert.equal(result.items.length, 50);
      assert.equal(result.more, true);
      const last = await hidden(`?before=${result.items[49].id}`);
      assert.equal(last.items[0].media, first.id);
      assert.equal(last.more, false);
      await api("DELETE", `playlists/${playlist}`, 200, client, { revision: 2 });
      assert.deepEqual((await hidden()).items, []);
    },
  );

  await t.test(
    "custom guide filters intersect provider labels, favorites and playlists through refresh",
    async () => {
      const source =
        '#EXTINF:-1 tvg-id="tv" group-title="News",Station\nhttps://media.invalid/station';
      const stage = async (data: string) =>
        (await api("POST", "playlist-uploads", 200, client, data)).json().upload;
      const add = async (name: string, data: string) =>
        (await api("POST", "playlists", 200, client, { name, upload: await stage(data) })).json()
          .id;
      // The first source classifies the shared URL as a movie.
      const film = await add("Films", source.replace(":-1", ":90"));
      const tv = await add("Live", source);
      const listing = { channel: "tv", title: "Daybreak", start: 1, stop: 601, description: "" };
      await api(
        "PUT",
        `playlists/${tv}/guide?revision=1`,
        200,
        client,
        `${JSON.stringify(listing)}\n{"end":1}\n`,
      );
      const page = async (extra: string) =>
        (await api("GET", `guide?start=0&${extra}`, 200, second)).json();
      const channel = (await page(`playlist=${tv}`)).items[0].id;
      const name = "My TV";
      const { id } = (
        await api("POST", "channel-groups", 200, client, { name, media: channel })
      ).json();
      const personal = `customGroup=${id}`;
      const filter = `${personal}&playlist=${tv}`;
      const labelPath = `media/${channel}/channel`;
      await api("GET", labelPath, 404, client);
      await api("PUT", labelPath, 204, client, {
        playlist: tv,
        name: "Breakfast",
        number: 99,
        revision: 0,
      });
      assert.equal(
        (await api("GET", `library?playlist=${film}`, 200, client)).json().items[0].title,
        "Station",
      );
      const member = async () =>
        (await api("GET", `channel-groups?media=${channel}`, 200, client)).json().groups[0].member;
      const search = async (extra: string) =>
        (await api("GET", `guide/search?q=day&${extra}`, 200, second)).json().items;
      assert.deepEqual((await page(personal)).items, []);
      assert.deepEqual((await page(`${filter}&favorites=true`)).items, []);
      assert.deepEqual(await search(`${filter}&group=Other`), []);
      assert.deepEqual(await search(`${filter}&favorites=true`), []);
      await api("PUT", `media/${channel}/favorite`, 200, client, { favorite: true });
      const both = `${filter}&group=News&favorites=true`;
      assert.equal((await page(both)).items[0].id, channel);
      assert.equal((await search(both))[0].id, channel);
      assert.equal((await search(both))[0].channel, "99 · Breakfast");
      assert.equal((await page(`${both}&after=${channel}`)).previous, 0);
      assert.equal((await page(`${filter}&group=Other&after=${channel}`)).previous, null);
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${tv}`, 200, client)).json().groups,
        ["News"],
      );
      await api("POST", "guide/hidden", 404, client, { media: channel });
      for (const extra of [{ group: "News" }, {}]) {
        await api("POST", "guide/hidden", 204, client, { playlist: tv, media: channel, ...extra });
        assert.deepEqual(await search(both), []);
        assert.deepEqual((await page(both)).items, []);
        assert.equal((await page(`${both}&after=${channel}`)).previous, null);
        assert.equal(
          (await api("GET", `library?playlist=${film}`, 200, client)).json().items[0].id,
          channel,
        );
        const [row] = (await api("GET", "guide/hidden", 200, second)).json().items;
        await api("DELETE", `guide/hidden/${row.id}`, 204, second);
        assert.equal((await search(both))[0].id, channel);
      }
      const foreign = (await api("POST", "channel-groups", 200, owner, { name })).json().id;
      for (const custom of [foreign, 2147483647]) {
        const invisible = `playlist=${tv}&customGroup=${custom}`;
        assert.deepEqual(await page(`${invisible}&after=${channel}`), {
          items: [],
          next: null,
          previous: null,
        });
        assert.deepEqual((await page(invisible)).items, []);
        assert.deepEqual(await search(invisible), []);
      }
      await api("DELETE", `channel-groups/${foreign}`, 204, owner, { revision: 1 });
      await api("DELETE", `playlists/${film}`, 200, client, { revision: 1 });
      assert.equal((await search(personal))[0].id, channel);
      await api("PUT", `playlists/${tv}`, 200, client, {
        name: "Live",
        enabled: false,
        revision: 2,
      });
      assert.equal(await member(), true);
      assert.deepEqual((await page(personal)).items, []);
      assert.deepEqual(await search(personal), []);
      await api("POST", "channel-groups", 409, client, { name: "Disabled", media: channel });
      await api("PUT", `playlists/${tv}`, 200, client, {
        name: "Live",
        enabled: true,
        revision: 3,
      });
      await api("PUT", `playlists/${tv}`, 200, client, {
        upload: await stage(source.replace("News", "Regional")),
        revision: 4,
      });
      assert.equal((await page(`${personal}&group=Regional&favorites=true`)).items[0].id, channel);
      assert.equal((await search(`${personal}&group=Regional`))[0].id, channel);
      assert.deepEqual((await page(both)).items, []);
      await api("DELETE", `playlists/${tv}`, 200, client, { revision: 5 });
      assert.equal(await member(), false);
      await api("DELETE", `channel-groups/${id}`, 204, client, { revision: 1 });
    },
  );

  await t.test(
    "guide updates match live IDs within a single playlist and roll back invalid input",
    async () => {
      const file = '#EXTINF:-1 tvg-id="station",GuideStation\nhttps://media.invalid/live/guide';
      async function add(name: string) {
        const upload = (await api("POST", "playlist-uploads", 200, client, file)).json().upload;
        return (await api("POST", "playlists", 200, client, { name, upload })).json().id;
      }
      const a = await add("Guide A"),
        b = await add("Guide B");
      const now = Math.floor(Date.now() / 1000);
      const entry = (title: string, offset: number, channel = "station") =>
        JSON.stringify({
          channel,
          title,
          start: now + offset,
          stop: now + offset + 600,
          description: "A show",
        });
      const current = entry("On air", -300);
      const future = entry("Later", 300);
      const feed = [
        future,
        current,
        current,
        entry("Old", -900),
        entry("Other", 100, "STATION"),
        '{"end":5}',
        "",
      ].join("\n");
      const guide = (id: number, revision = 1) => `playlists/${id}/guide?revision=${revision}`;
      const listings = async (id: number) =>
        (await api("GET", `library?playlist=${id}`, 200, client)).json().items[0]?.guide;
      await api("PUT", guide(a), 409, owner, feed);
      await api("PUT", guide(a), 415, client, {});
      assert.deepEqual((await api("PUT", guide(a), 200, client, feed)).json(), {
        processed: 3,
        skipped: 2,
      });
      await api("PUT", guide(a), 409, client, feed);
      assert.equal(await listings(b), undefined);
      const window = async (id: number, start = now) =>
        (await api("GET", `guide?playlist=${id}&start=${start}`, 200, client)).json().items;
      const channel = (await window(a))[0];
      assert.equal(channel.playlistName, "Guide A");
      const other = (await window(b))[0];
      assert.equal(other.playlistName, "Guide B");
      assert.deepEqual(other.guide, []);
      const shared = await api(
        "GET",
        `guide/channel?media=${channel.id}&start=${now}`,
        200,
        client,
      );
      assert.equal(shared.json().items[0].playlistName, "Guide A");
      assert.deepEqual(
        (
          await api("GET", `guide?start=${now}&after=${channel.id}&playlist=${a}`, 200, client)
        ).json(),
        { items: [], next: null, previous: 0 },
      );
      assert.deepEqual(
        (await window(a, now + 300))[0].guide.map((g: { title: string }) => g.title),
        ["Later"],
      );
      assert.deepEqual((await window(a, now - 900 - 10800))[0].guide, []);
      assert.equal((await window(a, now - 900))[0].guide.length, 3);
      assert.deepEqual(
        (await api("GET", `guide?start=${now}&playlist=${a}`, 200, owner)).json().items,
        [],
      );
      assert.deepEqual(
        (await api("GET", `guide?start=${now}&playlist=${a}&favorites=true`, 200, client)).json()
          .items,
        [],
      );
      await api("PUT", `media/${channel.id}/favorite`, 200, client, { favorite: true });
      const favorites = (
        await api("GET", `guide?start=${now}&playlist=${a}&favorites=true`, 200, client)
      ).json();
      assert.deepEqual(favorites.items, [{ ...channel, favorite: true }]);
      const mini = (start: number) =>
        `guide?ordered=true&nowNext=true&anchor=${channel.id}&playlist=${a}&favorites=true&start=${start}`;
      const previous = (await api("GET", mini(now - 900), 200, client)).json().items[0];
      const lookup = (start: number) =>
        `guide/channel?media=${channel.id}&playlist=${a}&favorites=true&start=${start}`;
      assert.deepEqual((await api("GET", lookup(now - 900), 200, client)).json(), {
        items: [previous],
        next: null,
      });
      const channelInfo = (await api("GET", lookup(now), 200, client)).json().items[0];
      assert.deepEqual(
        channelInfo.guide.map((show: { title: string }) => show.title),
        ["On air", "Later"],
      );
      assert.deepEqual(
        previous.guide.map((g: { title: string }) => g.title),
        ["Old", "On air"],
      );
      const gap = (await api("GET", mini(now - 86400), 200, client)).json().items[0];
      assert.deepEqual(
        gap.guide.map((g: { title: string }) => g.title),
        ["Old"],
      );
      assert.deepEqual((await api("GET", mini(now), 200, owner)).json().items, []);
      await api("GET", `${mini(now)}&after=1`, 400, client);
      const search = async (q: string, extra = "") =>
        (await api("GET", `guide/search?q=${q}&${extra}`, 200, client)).json().items;
      const match = {
        id: channel.id,
        channel: "GuideStation",
        title: "On air",
        start: now - 300,
        stop: now + 300,
      };
      const channels = `guide/channels?q=StAtIo&playlist=${a}&favorites=true`;
      assert.deepEqual((await api("GET", channels, 200, client)).json().items, [
        { id: channel.id, channel: "GuideStation" },
      ]);
      for (const extra of ["&group=Sports", "&after=" + channel.id])
        assert.deepEqual((await api("GET", channels + extra, 200, client)).json().items, []);
      assert.deepEqual((await api("GET", channels, 200, owner)).json().items, []);
      assert.deepEqual(await search("Ai%20ON", `playlist=${a}&favorites=true`), [match]);
      assert.deepEqual(await search("air", `playlist=${b}`), []);
      assert.deepEqual(await search("air", "group=Sports"), []);
      assert.deepEqual(
        await search("air", `afterStart=${match.start}&afterChannel=${match.id}`),
        [],
      );
      assert.deepEqual(
        (await api("GET", `guide/search?q=air&playlist=${a}`, 200, owner)).json().items,
        [],
      );
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${a}`, 200, owner)).json().groups,
        [],
      );
      assert.deepEqual(
        (await api("GET", `guide/groups?playlist=${a}`, 200, client)).json().groups,
        [channel.group],
      );
      assert.deepEqual(
        (await api("GET", `guide?start=${now}&playlist=${a}&group=Sports`, 200, client)).json()
          .items,
        [],
      );
      for (const bad of [
        "search?q=%27%3A%2A",
        "search?q=air&afterStart=0",
        "search?q=air&afterChannel=1",
        "groups?playlist=0",
        "groups?afterGroup=%00",
      ])
        await api("GET", `guide/${bad}`, 400, client);
      for (const query of [
        "",
        "start=-1",
        "start=1&after=-1",
        "start=1&favorites=no",
        "start=253402300799",
      ])
        await api("GET", `guide?${query}`, 400, client);
      assert.deepEqual(
        await listings(a),
        [current, future].map((line) => {
          const { channel, ...row } = JSON.parse(line);
          return row;
        }),
      );
      assert.match((await api("GET", "home", 200, client)).body, /On air/);
      assert.doesNotMatch((await api("GET", "home", 200, owner)).body, /On air/);
      for (const broken of [
        `${current}\n`.repeat(501),
        `${feed}after\n`,
        feed.replace('"end":5', '"end":1'),
        `${entry("unknown", 30, "other")}\n{"end":1}\n`,
        `${"x".repeat(9000)}\n`,
        "bad\n",
        `${entry("bad", 10).replace(/"stop":\d+/, '"stop":1')}\n{"end":1}\n`,
      ]) {
        await api("PUT", guide(a, 2), 422, client, broken);
      }
      assert.equal((await listings(a))[0].title, "On air");
      assert.deepEqual(await db.query("SELECT upload FROM guide_stage"), []);
      const alternate = feed.replaceAll("On air", "Alternate");
      await api("PUT", guide(b), 200, client, alternate);
      const versions = () =>
        db.query(
          "SELECT starts,xmin::text AS version FROM programmes WHERE playlist=$1 ORDER BY starts",
          [b],
        );
      const first = await versions();
      assert.ok(first.length > 0);
      await api("PUT", guide(b, 2), 200, client, alternate);
      assert.deepEqual(await versions(), first);
      assert.equal((await listings(b))[0].title, "Alternate");
      assert.deepEqual(await search("Alternate"), []);
      assert.deepEqual(await search("air"), [match]);
      await api("PUT", `playlists/${a}`, 200, client, {
        name: "Guide A",
        enabled: false,
        revision: 2,
      });
      assert.equal(await listings(a), undefined);
      assert.deepEqual(await window(a), []);
      assert.deepEqual(await search("air"), []);
      assert.equal((await search("Alternate"))[0].id, channel.id);
      assert.deepEqual(await search("Alternate", `playlist=${a}`), []);
      assert.match((await api("GET", "library?q=GuideStation", 200, client)).body, /Alternate/);
      await api("DELETE", `playlists/${a}`, 200, client, { revision: 3 });
      await api("DELETE", `playlists/${b}`, 200, client, { revision: 3 });
      assert.deepEqual(await db.query("SELECT playlist FROM programmes"), []);
    },
  );

  await t.test(
    "radio playlists keep stations out of TV listings and live history across refresh",
    async () => {
      const station =
        '#EXTINF:-1 radio="true" tvg-id="81" group-title="Music",Night FM\nhttps://media.invalid/live/test/secret/81.m3u8';
      const stage = async (file: string) =>
        (await api("POST", "playlist-uploads", 200, client, file)).json().upload;
      const { id } = (
        await api("POST", "playlists", 200, client, { name: "Radio", upload: await stage(station) })
      ).json();
      const list = async () =>
        (await api("GET", "playlists", 200, second))
          .json()
          .find((row: { id: number }) => row.id === id);
      assert.equal((await list()).radioOnly, true);
      const path = `library?playlist=${id}&kind=radio&q=Night`;
      assert.deepEqual((await api("GET", path, 200, owner)).json().items, []);
      const page = await api("GET", path, 200, second);
      assert.doesNotMatch(page.body, /secret|media\.invalid/);
      const [entry] = page.json().items;
      assert.equal(entry.kind, "radio");
      assert.equal(entry.group, "Music");
      const guide = async () =>
        (await api("GET", `guide?playlist=${id}&start=0`, 200, client)).json().items;
      assert.deepEqual(await guide(), []);
      const media = `media/${entry.id}`;
      await api("POST", `${media}/playback`, 404, owner);
      const slot = (await api("POST", `${media}/playback`, 201, client)).json().playbackId;
      await api("POST", `playback/${slot}/started`, 404, client);
      await api("DELETE", `playback/${slot}`, 204, client);
      assert.deepEqual((await api("GET", media, 200, client)).json(), { seconds: 0, revision: 0 });
      await api("PUT", `${media}/favorite`, 200, client, { favorite: true });
      const mixed = `${station}\n#EXTINF:-1,Radio TV\nhttps://media.invalid/live/test/secret/82.ts`;
      await api("PUT", `playlists/${id}`, 200, client, { revision: 1, upload: await stage(mixed) });
      assert.equal((await list()).radioOnly, false);
      assert.equal((await guide()).length, 1);
      assert.equal((await guide())[0].title, "Radio TV");
      assert.equal((await api("GET", path, 200, second)).json().items[0].favorite, true);
      await api("DELETE", `playlists/${id}`, 200, client, { revision: 2 });
    },
  );

  await t.test(
    "catch-up rechecks the corrected listing, source, owner, retention and playback limit",
    async () => {
      const liveUrl = "https://media.invalid/live/test/secret/7.m3u8";
      async function add(name: string, tags: string) {
        const file = `#EXTINF:-1 tvg-id="tv" ${tags},Replay station\n${liveUrl}`;
        const upload = (await api("POST", "playlist-uploads", 200, client, file)).json().upload;
        return (await api("POST", "playlists", 200, client, { name, upload })).json().id;
      }
      const first = await add("Live only", "");
      const playlist = await add(
        "Archive",
        'catchup="xc" catchup-days="3" nuvora-zone="Europe/Berlin"',
      );
      const start = Math.floor(Date.now() / 1000) - 3600;
      const show = { title: "News", start, stop: start + 1800 };
      const lines = [0, -4 * 86400, 7200].map((offset) =>
        JSON.stringify({
          ...show,
          channel: "regional",
          description: "",
          start: show.start + 3600 + offset,
          stop: show.stop + 3600 + offset,
        }),
      );
      await api(
        "PUT",
        `playlists/${playlist}/guide?revision=1&keepUnmatched=true`,
        200,
        client,
        `${lines.join("\n")}\n{"end":3}\n`,
      );
      const grid = async () =>
        (await api("GET", `guide?playlist=${playlist}&start=${start}`, 200, client)).json()
          .items[0];
      const media = (await grid()).id;
      await api("PUT", `playlists/${playlist}/guide/${media}`, 200, client, {
        revision: 2,
        channel: "regional",
        minutes: -60,
      });
      const item = await grid();
      assert.equal(item.guide[0].archiveDays, 3);
      assert.doesNotMatch(JSON.stringify(item), /secret|Europe|media\.invalid/);
      const path = `media/${media}/replay`;
      const request = { playlist, ...show };
      await api("POST", path, 401, "", request);
      await api("POST", path, 404, owner, request);
      await api("POST", path, 404, client, show);
      await api("POST", path, 404, client, { ...request, title: "Replaced" });
      await api("POST", path, 404, client, { ...request, stop: show.stop + 1 });
      for (const offset of [-4 * 86400, 7200, 3600])
        await api("POST", path, 404, client, {
          ...request,
          start: start + offset,
          stop: show.stop + offset,
        });
      await api("POST", "guide/hidden", 204, client, { media });
      await api("POST", path, 404, client, request);
      const [hidden] = (await api("GET", "guide/hidden", 200, client)).json().items;
      await api("DELETE", `guide/hidden/${hidden.id}`, 204, client);
      await db.query("UPDATE accounts SET playback_limit=1 WHERE id=$1", [user.id]);
      const slot = (await api("POST", path, 201, client, request)).json();
      assert.equal(slot.liveUrl, liveUrl);
      assert.equal(slot.zone, "Europe/Berlin");
      await api("POST", path, 409, second, request);
      await api("POST", `media/${media}/playback`, 409, client);
      await api("POST", `playback/${slot.playbackId}/started`, 404, client);
      await api("PUT", `playback/${slot.playbackId}`, 204, client);
      await api("DELETE", `playback/${slot.playbackId}`, 204, client);
      await db.query("UPDATE accounts SET playback_limit=NULL WHERE id=$1", [user.id]);
      await api("DELETE", `playlists/${playlist}`, 200, client, { revision: 3 });
      await api("POST", path, 404, client, request);
      await api("DELETE", `playlists/${first}`, 200, client, { revision: 1 });
    },
  );

  await t.test(
    "programme artwork is private, source-specific and follows corrected times",
    async () => {
      const file = '#EXTINF:-1 tvg-id="tv",Arts\nhttps://media.invalid/live/art';
      const add = async (name: string) => {
        const upload = (await api("POST", "playlist-uploads", 200, client, file)).json().upload;
        return (await api("POST", "playlists", 200, client, { name, upload })).json().id;
      };
      const first = await add("No art");
      const id = await add("With art");
      const link = "https://images.invalid/poster?token=sample";
      const show = {
        channel: "alt",
        start: 7200,
        stop: 10800,
        title: "Arts",
        description: "Details",
        artwork: link,
      };
      const feed = (entry: object) => `${JSON.stringify(entry)}\n{"end":1}\n`;
      const upload = `playlists/${id}/guide?revision=1&keepUnmatched=true`;
      await api("PUT", upload, 200, client, feed(show));
      const [stored] = await db.query<{ artwork: string }>(
        "SELECT artwork FROM programmes WHERE playlist=$1",
        [id],
      );
      assert.ok(stored?.artwork && !stored.artwork.includes("sample"));
      const grid = async () =>
        (await api("GET", `guide?playlist=${id}&start=3600`, 200, client)).json().items[0];
      const media = (await grid()).id;
      await api("PUT", `playlists/${id}/guide/${media}`, 200, client, {
        revision: 2,
        channel: "alt",
        minutes: -60,
      });
      const item = await grid();
      assert.equal(item.guide[0].hasArtwork, true);
      assert.doesNotMatch(JSON.stringify(item), /sample|images\.invalid/);
      const path = `guide/artwork?media=${media}&start=3600`;
      const scoped = `${path}&playlist=${id}`;
      await api("GET", scoped, 401);
      await api("GET", scoped, 404, owner);
      await api("GET", path, 404, client);
      await api("GET", scoped.replace("3600", "7200"), 404, client);
      assert.deepEqual((await api("GET", scoped, 200, client)).json(), {
        url: link,
        title: "Arts",
        stop: 7200,
      });
      await api("POST", "guide/hidden", 204, client, { media });
      await api("GET", scoped, 404, client);
      const [hidden] = (await api("GET", "guide/hidden", 200, client)).json().items;
      await api("DELETE", `guide/hidden/${hidden.id}`, 204, client);
      await api("DELETE", `playlists/${first}`, 200, client, { revision: 1 });
      assert.equal((await api("GET", path, 200, client)).json().url, link);
      await api(
        "PUT",
        `playlists/${id}/guide?revision=3`,
        200,
        client,
        feed({ ...show, artwork: "https://user:pass@images.invalid/a" }),
      );
      assert.equal((await grid()).guide[0].hasArtwork, undefined);
      await api("GET", path, 404, client);
      const lookup = path + "&library=1";
      const poster = async () => (await api("GET", lookup, 200, client)).json().url;
      assert.equal(await poster(), null);
      const addFilm = async (year: number) => {
        const row = `#EXTINF:90 tvg-logo="https://images.invalid/${year}.jpg",Arts (${year})\nhttps://media.invalid/${year}.mp4`;
        const upload = (await api("POST", "playlist-uploads", 200, client, row)).json().upload;
        return (
          await api("POST", "playlists", 200, client, { name: "Film " + year, upload })
        ).json().id;
      };
      const movie = await addFilm(2020);
      assert.equal(await poster(), "https://images.invalid/2020.jpg");
      await api("GET", lookup, 404, owner);
      const remake = await addFilm(2024);
      assert.equal(await poster(), null);
      await api("DELETE", `playlists/${remake}`, 200, client, { revision: 1 });
      await api("DELETE", `playlists/${movie}`, 200, client, { revision: 1 });
      assert.equal(await poster(), null);
      await api("DELETE", `playlists/${id}`, 200, client, { revision: 4 });
    },
  );

  await t.test(
    "manual guide assignment and time corrections follow the live item in one playlist",
    async () => {
      const file = '#EXTINF:-1 tvg-id="auto",MapStation\nhttps://media.invalid/live/map';
      async function stage(text = file) {
        return (await api("POST", "playlist-uploads", 200, client, text)).json().upload;
      }
      const add = async (name: string) =>
        (await api("POST", "playlists", 200, client, { name, upload: await stage() })).json().id;
      const a = await add("Mapping"),
        b = await add("Other");
      const now = Math.floor(Date.now() / 1000);
      const show = {
        channel: "actual.id",
        title: "Mapped",
        start: now + 3300,
        stop: now + 3900,
        description: "Details",
      };
      const feed = `${JSON.stringify(show)}\n{"end":1}\n`;
      const path = `playlists/${a}`;
      const read = async (id: number) =>
        (await api("GET", `library?playlist=${id}`, 200, client)).json().items[0];
      const media = (await read(a)).id;
      const settings = `${path}/guide/${media}`;
      const edit = { revision: 2, channel: show.channel, minutes: -60 };
      await api("PUT", `${path}/guide?revision=1`, 422, client, feed);
      await api("PUT", `${path}/guide?revision=1&keepUnmatched=true`, 200, client, feed);
      assert.equal((await read(a)).guide, undefined);
      assert.deepEqual((await api("GET", `${settings}?q=ACT`, 200, client)).json(), {
        revision: 2,
        provider: "auto",
        channel: null,
        minutes: 0,
        ids: ["actual.id"],
        more: false,
      });
      assert.deepEqual(
        (await api("GET", `${settings}?after=actual.id`, 200, client)).json().ids,
        [],
      );
      await api("GET", settings, 404, owner);
      await api("PUT", settings, 409, owner, edit);
      for (const bad of [
        { minutes: 1441 },
        { minutes: -1441 },
        { minutes: 1.5 },
        { channel: " " },
        { channel: "\0" },
      ])
        await api("PUT", settings, 400, client, { ...edit, ...bad });
      assert.deepEqual((await api("PUT", settings, 200, client, edit)).json(), { revision: 3 });
      await api("PUT", settings, 409, client, edit);
      const corrected = {
        title: show.title,
        start: now - 300,
        stop: now + 300,
        description: "Details",
      };
      assert.deepEqual((await read(a)).guide, [corrected]);
      assert.equal((await read(b)).guide, undefined);
      const grid = async (start: number) =>
        (await api("GET", `guide?playlist=${a}&start=${start}`, 200, client)).json().items[0].guide;
      assert.deepEqual(await grid(now), [corrected]);
      assert.deepEqual(await grid(corrected.stop), []);
      assert.deepEqual((await api("GET", "guide/search?q=mapped", 200, client)).json().items, [
        {
          id: media,
          channel: "MapStation",
          title: show.title,
          start: corrected.start,
          stop: corrected.stop,
        },
      ]);
      assert.deepEqual(
        (
          await api(
            "GET",
            `guide/search?q=mapped&afterStart=${corrected.start}&afterChannel=${media}`,
            200,
            client,
          )
        ).json().items,
        [],
      );
      await api("PUT", `${path}/guide?revision=3`, 200, client, feed);
      await api("PUT", path, 200, client, {
        revision: 4,
        upload: await stage(file.replace("auto", "new")),
      });
      assert.deepEqual((await read(a)).guide, [corrected]);
      await api("PUT", settings, 200, client, { revision: 5, channel: null, minutes: 0 });
      assert.equal((await read(a)).guide, undefined);
      await api("PUT", settings, 200, client, { ...edit, revision: 6, minutes: 90 });
      assert.equal((await read(a)).guide[0].start, show.start + 5400);
      await api("PUT", path, 200, client, {
        revision: 7,
        upload: await stage(file.replace("/map", "/another")),
      });
      assert.deepEqual(
        await db.query("SELECT media FROM guide_settings WHERE playlist=$1", [a]),
        [],
      );
      await api("DELETE", path, 200, client, { revision: 8 });
      await api("DELETE", `playlists/${b}`, 200, client, { revision: 1 });
    },
  );

  await t.test(
    "portal references require an authorized upload and playback reservation",
    async () => {
      const ref = "nuvora-portal:1234567890abcdef1234567890abcdef:77";
      const file = `#EXTINF:-1 tvg-id="news.example" group-title="News",DailyStation\n${ref}\n`;
      await api("POST", "playlist-uploads", 422, client, file);
      await api("POST", "portal-uploads", 422, client, file.replace(ref, "https://media.invalid"));
      await api("POST", "portal-uploads", 422, client, file.replace(":77", ":../77"));
      const upload = async () =>
        (await api("POST", "portal-uploads", 200, client, file)).json().upload;
      const created = (
        await api("POST", "playlists", 200, client, { name: "Daily", upload: await upload() })
      ).json();
      const library = await api("GET", `library?playlist=${created.id}`, 200, client);
      assert.ok(!library.body.includes(ref));
      const [item] = library.json().items;
      assert.equal(item.providerId, "news.example");
      const path = `media/${item.id}/playback`;
      await api("POST", path, 404, owner);
      const play = async (handle: string) => {
        const result = (await api("POST", path, 201, client)).json();
        assert.equal(result.portal, ref);
        assert.equal(result.handle, handle);
        assert.equal(result.url, undefined);
        await api("DELETE", `playback/${result.playbackId}`, 204, client);
      };
      await play(created.handle);
      const list = `playlists/${created.id}`;
      const refreshed = (
        await api("PUT", list, 200, client, { revision: 1, upload: await upload() })
      ).json();
      assert.notEqual(refreshed.handle, created.handle);
      await play(refreshed.handle);
      await api("PUT", list, 200, client, { revision: 2, name: "Daily", enabled: false });
      await api("POST", path, 404, client);
      await api("DELETE", list, 200, client, { revision: 3 });
    },
  );

  await t.test("only confirmed live starts enter private, clearable channel history", async () => {
    const history = "library?kind=liveHistory";
    const read = async (cookie = second, query = "") =>
      (await api("GET", history + query, 200, cookie)).json();
    const open = async (path: string) =>
      `playback/${(await api("POST", `${path}/playback`, 201, client)).json().playbackId}`;
    const live = (await api("GET", "library?kind=live", 200, client)).json().items;
    const a = live[0].id;
    const b = live[1].id;
    const movie = await open(media);
    await api("POST", `${movie}/started`, 404, client);
    await api("DELETE", movie, 204, client);
    const failed = await open(`media/${a}`);
    await api("DELETE", failed, 204, client);
    await api("POST", `${failed}/started`, 404, client);
    const first = await open(`media/${a}`);
    await api("POST", `${first}/started`, 404, second);
    await api("POST", `${first}/started`, 404, owner);
    assert.deepEqual((await read()).items, []);
    await api("POST", `${first}/started`, 204, client);
    const next = await open(`media/${b}`);
    await api("POST", `${next}/started`, 204, client);
    await api("POST", `${first}/started`, 204, client);
    const ids = (rows: { id: number }[]) => rows.map((row) => row.id);
    assert.deepEqual(ids((await read()).items), [b, a]);
    await api("DELETE", first, 204, client);
    const replay = await open(`media/${a}`);
    await api("POST", `${replay}/started`, 204, client);
    const shelf = async () => (await api("GET", "home", 200, second)).json().liveHistory;
    assert.deepEqual(ids(await shelf()), [a, b]);
    assert.deepEqual((await read(owner)).items, []);
    await api("DELETE", "live-history", 401);
    await api("DELETE", "live-history", 204, owner);
    await api("POST", "guide/hidden", 204, client, { media: a });
    const [hidden] = (await api("GET", "guide/hidden", 200, client)).json().items;
    assert.deepEqual(ids(await shelf()), [b]);
    assert.deepEqual(ids((await read()).items), [b]);
    await api("DELETE", "live-history", 204, second);
    await api("POST", `${replay}/started`, 204, client);
    await api("DELETE", `guide/hidden/${hidden.id}`, 204, client);
    assert.deepEqual(await shelf(), []);
    assert.deepEqual((await api("GET", media, 200, client)).json(), { seconds: 10, revision: 1 });
    await api("DELETE", replay, 204, client);
    await api("DELETE", next, 204, client);
    const expired = await open(`media/${b}`);
    await db.query("UPDATE playbacks SET expires=now()");
    await api("POST", `${expired}/started`, 404, client);
    assert.deepEqual((await read()).items, []);

    await db.query(
      `UPDATE media SET live_watched=id WHERE id IN
        (SELECT id FROM media WHERE owner=$1 AND visible AND kind='live' ORDER BY id LIMIT 52)`,
      [user.id],
    );
    assert.equal((await shelf()).length, 10);
    const page = await read();
    assert.equal(page.items.length, 50);
    const tail = await read(second, `&after=${page.next}`);
    assert.equal(tail.next, null);
    assert.equal(new Set(ids([...page.items, ...tail.items])).size, 52);
    await api("DELETE", "live-history", 204, client);
  });

  const limitPath = `${policy}/playback-limit`;
  const start = `${media}/playback`;
  await t.test(
    "playback limits admit one competing player and bind renewal to its device",
    async () => {
      const actor = (await api("GET", "me", 200, owner)).json();
      await api("POST", start, 401);
      await api("POST", start, 404, owner);
      await api("PUT", limitPath, 403, client, { playbackLimit: 1 });
      await api("PUT", `users/${actor.id}/playback-limit`, 404, owner, { playbackLimit: 1 });
      for (const playbackLimit of [false, 0, -1, 1.5, 2147483648, "1"]) {
        await api("PUT", limitPath, 400, owner, { playbackLimit });
      }
      await api("PUT", limitPath, 200, owner, { playbackLimit: 1 });
      assert.equal((await api("GET", "me", 200, client)).json().playbackLimit, 1);
      const cookies = [client, second];
      const starts = await Promise.all(
        cookies.map((cookie) =>
          app.inject({
            method: "POST",
            url: `/api/${start}`,
            headers: { cookie, "x-nuvora": "1" },
          }),
        ),
      );
      assert.deepEqual(starts.map((r) => r.statusCode).sort(), [201, 409]);
      const i = starts.findIndex((r) => r.statusCode === 201);
      const stream = starts[i]?.json();
      assert.match(stream.url, /secret=hidden/);
      assert.equal(stream.seconds, 10);
      assert.doesNotMatch(starts[1 - i]?.body ?? "", /secret|media.invalid/);
      const path = `playback/${stream.playbackId}`;
      const player = cookies[i];
      const other = cookies[1 - i];
      await api("POST", start, 409, player);
      await api("PUT", path, 404, other);
      await api("DELETE", path, 204, other);
      await api("PUT", path, 204, player);
      assert.equal((await api("GET", "overview", 200, owner)).json().activePlaybacks, 1);
      await api("POST", path + "/pause", 404, other);
      await api("POST", path + "/pause", 204, player);
      await api("PUT", path, 204, player);
      assert.equal((await api("GET", "overview", 200, owner)).json().activePlaybacks, 0);
      const competing = (await api("POST", start, 201, other)).json();
      await api("POST", path + "/resume", 409, player);
      await api("DELETE", "playback/" + competing.playbackId, 204, other);
      await api("POST", path + "/resume", 204, player);
      await api("POST", path + "/resume", 204, player);
      assert.equal((await api("GET", "overview", 200, owner)).json().activePlaybacks, 1);
      await db.query("UPDATE playbacks SET expires=now()");
      await api("PUT", path, 404, player);
      assert.equal((await api("GET", "overview", 200, owner)).json().activePlaybacks, 0);
      const next = (await api("POST", start, 201, other)).json();
      await api("DELETE", path, 204, player);
      await api("PUT", `playback/${next.playbackId}`, 204, other);
      await api("DELETE", `playback/${next.playbackId}`, 204, other);
      assert.equal(
        (await api("GET", "audit", 200, owner)).json()[0].description,
        "Set playback limit to 1",
      );
    },
  );
  await t.test("folder files reserve a session slot without identifying a share", async () => {
    const path = "folders/playback";
    await api("POST", path, 401, undefined, {});
    const { playbackId } = (await api("POST", path, 201, client, {})).json();
    await api("POST", start, 409, second);
    await api("POST", path, 409, second, {});
    const lease = `playback/${playbackId}`;
    await api("PUT", lease, 404, second);
    await api("PUT", lease, 204, client);
    await api("DELETE", lease, 204, client);
  });
  await t.test(
    "personal media servers share the account limit and expose no library item",
    async () => {
      const path = "media-server/playback";
      const payload = { origin: "http://movie.invalid" };
      await api("POST", path, 401, undefined, payload);
      for (const origin of [
        "ftp://movie.invalid",
        "https://name@movie.invalid",
        "https://movie.invalid/token",
      ]) {
        await api("POST", path, 400, client, { origin });
      }
      const slot = (await api("POST", path, 201, client, payload)).json();
      assert.deepEqual(Object.keys(slot), ["playbackId"]);
      await api("POST", start, 409, second);
      await api("POST", path, 409, second, payload);
      const lease = `playback/${slot.playbackId}`;
      await api("POST", `${lease}/started`, 404, client);
      await api("PUT", lease, 404, second);
      await api("PUT", lease, 204, client);
      await api("DELETE", lease, 204, client);
    },
  );
  await t.test(
    "addon playback accepts HTTP origins, ignores retired rules and enforces capacity",
    async () => {
      const origin = "http://addon.invalid",
        path = "addons/playback";
      await api("GET", "addons", 401);
      assert.deepEqual((await api("GET", "addons", 200, client)).json(), {
        revision: 1,
        personal: true,
        rules: [],
      });
      await api("PUT", "addons", 404, owner, { revision: 1, personal: false, rules: [] });
      for (const bad of ["file://addon.invalid", `${origin}/secret`, "https://u@addon.invalid"])
        await api("POST", path, 400, client, { origin, addons: [bad] });
      const { playbackId } = (
        await api("POST", path, 201, client, { origin, addons: [origin] })
      ).json();
      await api("POST", start, 409, second);
      await api("PUT", `playback/${playbackId}`, 204, client);
      await api("DELETE", `playback/${playbackId}`, 204, client);
    },
  );
  await t.test(
    "unlimited players survive a lower limit until they release or sign out",
    async () => {
      await api("PUT", limitPath, 200, owner, { playbackLimit: null });
      const tab = (await api("POST", start, 201, client)).json();
      const active = (await api("GET", "devices", 200, second))
        .json()
        .find((d: { activePlaybacks: number }) => d.activePlaybacks);
      assert.equal(active.activePlaybacks, 1);
      const stop = `devices/${active.id}/stop-playback`;
      const review = { activePlaybacks: 1, lastPlaybackId: tab.playbackId };
      await api("POST", stop, 404, owner, review);
      await api("POST", stop, 204, second, review);
      await api("PUT", `playback/${tab.playbackId}`, 404, client);
      await api("GET", "me", 200, client);
      const first = (await api("POST", start, 201, client)).json();
      const next = (await api("POST", start, 201, second)).json();
      await api("PUT", limitPath, 200, owner, { playbackLimit: 1 });
      await api("PUT", `playback/${first.playbackId}`, 204, client);
      await api("PUT", `playback/${next.playbackId}`, 204, second);
      await api("POST", start, 409, second);
    },
  );
  await t.test("policy applies immediately, logout and disable revoke sessions", async () => {
    await api("PUT", policy, 200, owner, { canImport: false, disabled: false });
    await api("GET", "playlists", 403, client);
    const live = (await api("GET", "guide?start=0", 200, client)).json().items[0].id;
    const logoPath = `media/${live}/logo`;
    await api("PUT", logoPath, 204, client, { pixels: "A".repeat(32768), revision: 0 });
    await api("PUT", logoPath, 204, client, { pixels: null, revision: 1 });
    const moveTop = async () => {
      const [a, b] = (await api("GET", "guide?ordered=true&start=0", 200, client)).json().items;
      await api("PUT", "guide/order", 204, client, {
        source: { id: a.id, position: a.channelPosition },
        target: { id: b.id, position: b.channelPosition },
      });
    };
    await moveTop();
    await moveTop();
    await api("POST", "guide/hidden", 204, client, { media: live });
    const [hidden] = (await api("GET", "guide/hidden", 200, client)).json().items;
    await api("DELETE", `guide/hidden/${hidden.id}`, 204, client);
    await api("PUT", `media/${live}/channel`, 204, client, {
      name: "My station",
      number: null,
      revision: 0,
    });
    await api("PUT", `media/${live}/channel`, 204, client, {
      name: null,
      number: null,
      revision: 1,
    });
    const { id } = (
      await api("POST", "channel-groups", 200, client, { name: "Personal", media: live })
    ).json();
    await api("PUT", `channel-groups/${id}/members/${live}`, 204, client, {
      revision: 1,
      member: false,
    });
    await api("DELETE", `channel-groups/${id}`, 204, client, { revision: 2 });
    await api("PUT", "playlists/order", 403, client, { expected: [1], order: [1] });
    await api("PUT", "playlists/1/guide?revision=1", 403, client, "test");
    await api("GET", "playlists/1/guide/1", 403, client);
    await api("PUT", "playlists/1/guide/1", 403, client, {
      revision: 1,
      channel: null,
      minutes: 0,
    });
    await api("POST", "portal-uploads", 403, client, "test");
    await api("POST", "playlist-uploads", 403, client, "https://media.invalid");
    await api("POST", "playlist", 403, client, playlist);
    await api("POST", "logout", 204, client);
    await api("GET", "me", 401, client);
    assert.equal((await db.query("SELECT * FROM playbacks")).length, 1);
    await api("PUT", policy, 200, owner, { canImport: false, disabled: true });
    assert.equal((await db.query("SELECT * FROM playbacks")).length, 0);
    await api("GET", "me", 401, second);
    const stats = (await api("GET", "overview", 200, owner)).json();
    assert.deepEqual(stats.accounts, { total: 2, disabled: 1, signedIn: 1, devices: 1 });
    assert.deepEqual(stats.library, { live: 502, vod: 1, radio: 0, episode: 0 });
    await api("PUT", policy, 200, owner, { canImport: false, disabled: false });
    await api("GET", "me", 401, second);
    const history = (await api("GET", "audit", 200, owner)).json();
    assert.equal(history.length, 7);
    assert.equal(
      history.filter((row: { action: string }) => row.action === "addon_policy").length,
      0,
    );
    assert.equal(
      history.filter((row: { description: string }) => row.description.includes("Recording "))
        .length,
      0,
    );
  });
  const beforeRestart = await auth(credentials);
  await t.test(
    "theme inheritance respects server defaults, explicit choices, locks and resets",
    async () => {
      const active = beforeRestart;
      const defaults = "settings/defaults/appearance";
      const view = "settings/appearance";
      const manage = `${policy}/appearance`;
      const me = async () => (await api("GET", "me", 200, active)).json();
      assert.equal((await me()).preferredTheme, null);
      await api("PUT", defaults, 403, active, { defaultTheme: "light" });
      await api("PUT", defaults, 400, owner, { defaultTheme: "invalid" });
      await api("PUT", defaults, 200, owner, { defaultTheme: "light" });
      assert.equal((await me()).theme, "light");
      await api("PUT", view, 200, active, { theme: "light" });
      await api("PUT", defaults, 200, owner, { defaultTheme: "oled" });
      assert.equal((await me()).theme, "light");
      assert.equal((await me()).defaultTheme, "oled");
      await api("PUT", view, 200, active, { theme: null });
      assert.equal((await me()).theme, "oled");
      await api("PUT", view, 200, active, { theme: "dark" });
      await api("PUT", manage, 200, owner, { lockedTheme: "light" });
      await api("PUT", view, 403, active, { theme: null });
      await api("DELETE", manage, 403, active);
      const managed = await me();
      assert.equal(managed.theme, "light");
      assert.equal(managed.preferredTheme, "dark");
      const reset = (await api("DELETE", manage, 200, owner)).json();
      assert.equal(reset.lockedTheme, null);
      assert.equal(reset.preferredTheme, null);
      assert.equal(reset.theme, "oled");
      assert.equal((await api("GET", "audit", 200, owner)).json()[0].action, "appearance_reset");
      await api("PUT", defaults, 200, owner, { defaultTheme: "dark" });
    },
  );
  await t.test("profile theme follows group, lock and reset across devices", async () => {
    const install = token().slice(0, 32);
    const signIn = async () =>
      `nuvora=${(await api("POST", "login", 200, "", credentials, install)).cookies[0]?.value}`;
    const a = await signIn();
    const b = await auth(credentials);
    const me = async (cookie: string) => (await api("GET", "me", 200, cookie)).json();
    const group = { name: "Family", theme: "light" };
    const member = `${policy}/group`;
    const lock = `${policy}/appearance`;
    const device = "settings/appearance";
    await api("GET", "groups", 403, a);
    await api("POST", "groups", 403, a, group);
    await api("POST", "groups", 400, owner, { ...group, name: "   " });
    const { id } = (await api("POST", "groups", 201, owner, group)).json();
    await api("POST", "groups", 409, owner, { ...group, name: "family" });
    await api("PUT", member, 403, a, { groupId: id });
    await api("PUT", member, 404, owner, { groupId: id + 1 });
    await api("PUT", member, 400, owner, { groupId: 0 });
    await api("PUT", member, 200, owner, { groupId: id });
    assert.equal((await me(a)).theme, "light");
    await api("PUT", `groups/${id}`, 200, owner, { ...group, theme: "oled" });
    assert.equal((await me(b)).theme, "oled");
    await api("PUT", "settings/appearance", 200, b, { theme: "light" });
    await api("PUT", device, 400, a, { theme: "dark", account: 1 });
    await api("PUT", device, 200, a, { theme: "dark" });
    assert.equal((await me(a)).theme, "dark");
    assert.equal((await me(b)).theme, "dark");
    await api("POST", "logout", 204, a);
    const restored = await signIn();
    assert.equal((await me(restored)).theme, "dark");
    const pairing = (await api("POST", "pairing", 200, owner)).json();
    const different = (await api("POST", "pairing/redeem", 200, "", pairing, install)).json();
    assert.equal(different.deviceTheme, undefined);
    await api("PUT", lock, 200, owner, { lockedTheme: "oled" });
    await api("PUT", device, 403, restored, { theme: null });
    await api("PUT", device, 403, b, { theme: "light" });
    assert.equal((await me(restored)).theme, "oled");
    await api("PUT", lock, 200, owner, { lockedTheme: null });
    assert.equal((await me(restored)).theme, "dark");
    await api("PUT", device, 200, b, { theme: "dark" });
    await api("DELETE", lock, 200, owner);
    assert.equal((await me(b)).deviceTheme, undefined);
    assert.equal((await me(restored)).theme, "oled");
    await api("PUT", member, 200, owner, { groupId: null });
    assert.equal((await me(b)).theme, "dark");
    await api("PUT", member, 200, owner, { groupId: id });
    await api("DELETE", `groups/${id}`, 403, b);
    await api("DELETE", `groups/${id}`, 204, owner);
    assert.equal((await me(b)).groupId, null);
    assert.equal((await me(b)).theme, "dark");
  });
  await t.test(
    "a locked theme wins across logins without destroying the user preference",
    async () => {
      const active = await auth(credentials);
      const preferences = "settings/appearance";
      const lock = `${policy}/appearance`;
      await api("PUT", preferences, 400, active, { theme: "unknown" });
      await api("PUT", preferences, 200, active, { theme: "light" });
      await api("PUT", lock, 403, active, { lockedTheme: "dark" });
      await api("PUT", lock, 200, owner, { lockedTheme: "oled" });
      await api("PUT", preferences, 403, active, { theme: "dark" });
      const loggedIn = await auth(credentials);
      const managed = (await api("GET", "me", 200, loggedIn)).json();
      assert.equal(managed.theme, "oled");
      assert.equal(managed.lockedTheme, "oled");
      await api("PUT", lock, 200, owner, { lockedTheme: null });
      assert.equal((await api("GET", "me", 200, active)).json().theme, "light");
    },
  );
  await t.test(
    "device limits serialize concurrent logins and preserve renewal and unused codes",
    async () => {
      const member = { username: "limited", password: token() };
      const created = (
        await api("POST", "users", 201, owner, { ...member, newProfile: {} })
      ).json();
      assert.equal(created.deviceLimit, null);
      const path = `users/${created.id}/device-limit`;
      const actor = (await api("GET", "me", 200, owner)).json();
      await api("PUT", `users/${actor.id}/device-limit`, 404, owner, { deviceLimit: 1 });
      for (const deviceLimit of [0, -1, 1.5, 2147483648, false, "1", ""])
        await api("PUT", path, 400, owner, { deviceLimit });
      const limit = async (deviceLimit: number | null) => {
        const account = (await api("PUT", path, 200, owner, { deviceLimit })).json();
        assert.equal(account.deviceLimit, deviceLimit);
      };
      await limit(1);
      const login = (remoteAddress: string) =>
        app.inject({
          method: "POST",
          url: "/api/login",
          remoteAddress,
          headers: { "x-nuvora": "1" },
          payload: member,
        });
      const results = await Promise.all([login("192.0.2.5"), login("192.0.2.6")]);
      assert.deepEqual(results.map((r) => r.statusCode).sort(), [200, 409]);
      assert.equal(results.find((r) => r.statusCode === 409)?.cookies.length, 0);
      const winner = results.find((r) => r.statusCode === 200);
      assert.ok(winner);
      const renewal = winner.cookies.find((c) => c.name === "nuvora_refresh");
      const fresh = await api("POST", "refresh", 204, `nuvora_refresh=${renewal?.value}`);
      const first = `nuvora=${fresh.cookies[0]?.value}`;
      await api("PUT", path, 403, first, { deviceLimit: null });
      const pair = (await api("POST", "pairing", 200, first)).json();
      await api("POST", "pairing/redeem", 409, "", pair);
      await api("POST", "pairing/preview", 200, "", pair);
      await limit(2);
      const redeem = (remoteAddress: string) =>
        app.inject({
          method: "POST",
          url: "/api/pairing/redeem",
          remoteAddress,
          headers: { "x-nuvora": "1" },
          payload: pair,
        });
      const redemptions = await Promise.all([redeem("192.0.2.8"), redeem("192.0.2.9")]);
      assert.deepEqual(redemptions.map((r) => r.statusCode).sort(), [200, 401]);
      const result = redemptions.find((r) => r.statusCode === 200);
      assert.ok(result);
      const second = `nuvora=${result.cookies[0]?.value}`;
      await limit(1);
      await api("GET", "me", 200, first);
      await api("GET", "me", 200, second);
      assert.equal((await login("192.0.2.7")).statusCode, 409);
      await api("POST", "logout", 204, second);
      await db.query("UPDATE sessions SET expires=now() WHERE account=$1", [created.id]);
      assert.equal((await login("192.0.2.7")).statusCode, 200);
      await limit(null);
      assert.equal((await login("192.0.2.7")).statusCode, 200);
    },
  );
  const templates = "appearance-templates";
  const night = { name: "Night", mode: "lock", theme: "oled" };
  const initial = (await api("POST", templates, 201, owner, night)).json();
  await api("GET", "playlists", 403, beforeRestart);
  const station = (await api("GET", "library?kind=live", 200, beforeRestart)).json().items[0];
  const lease = (await api("POST", `media/${station.id}/playback`, 201, beforeRestart)).json();
  await api("POST", `playback/${lease.playbackId}/started`, 204, beforeRestart);
  await api("POST", "logout", 204, beforeRestart);
  await app.close();
  const reopened = await connect(join(dir, "database"), url);
  app = await server(reopened);
  const again = await auth(credentials);
  await t.test(
    "members without import rights can revisit and clear channels after restart",
    async () => {
      const shelf = async () => (await api("GET", "home", 200, again)).json().liveHistory;
      assert.equal((await shelf())[0].id, station.id);
      await api("POST", "guide/hidden", 204, again, { media: station.id, group: station.group });
      assert.deepEqual(await shelf(), []);
      const [hidden] = (await api("GET", "guide/hidden", 200, again)).json().items;
      await api("DELETE", `guide/hidden/${hidden.id}`, 204, again);
      assert.equal((await shelf())[0].id, station.id);
      await api("DELETE", "live-history", 204, again);
      assert.deepEqual(await shelf(), []);
    },
  );
  assert.equal((await api("GET", media, 200, again)).json().seconds, 10);
  assert.equal((await api("GET", "me", 200, again)).json().playbackLimit, 1);
  await api("POST", "playlist", 403, again, playlist);
  assert.equal((await api("GET", "me", 200, again)).json().theme, "light");
  await t.test("templates survive restart and apply atomically across devices", async () => {
    assert.deepEqual((await api("GET", templates, 200, owner)).json(), [initial]);
    const path = `${templates}/${initial.id}`;
    const second = (
      await api("POST", "users", 201, owner, {
        newProfile: {},
        username: "template-target",
        password: token(),
      })
    ).json();
    const adminId = (await api("GET", "me", 200, owner)).json().id;
    const members = [second.id, user.id];
    const batch = { revision: 1, members };
    const endpoint = `${path}/apply`;
    const me = async () => (await api("GET", "me", 200, again)).json();
    await api("GET", templates, 401);
    await api("GET", templates, 403, again);
    await api("POST", templates, 403, again, night);
    await api("PUT", path, 403, again, { ...night, revision: 1 });
    await api("DELETE", `${path}?revision=1`, 403, again);
    await api("POST", endpoint, 403, again, batch);
    await api("POST", templates, 409, owner, { ...night, name: "night" });
    await api("POST", templates, 400, owner, { ...night, mode: "admin" });
    await api("POST", templates, 400, owner, { ...night, name: "   " });
    await api("POST", endpoint, 400, owner, { ...batch, canImport: true });
    for (const ids of [[], [0], [user.id, user.id], Array.from({ length: 101 }, (_, i) => i + 1)])
      await api("POST", endpoint, 400, owner, { ...batch, members: ids });
    for (const id of [adminId, 2147483647])
      await api("POST", endpoint, 404, owner, { ...batch, members: [user.id, id] });
    assert.equal((await me()).lockedTheme, null);
    await api("PUT", "settings/device/appearance", 404, again, { theme: "dark" });
    // Reject the last audit insert and require rollback of the whole batch.
    await reopened.query(
      `ALTER TABLE audit ADD CONSTRAINT test_batch CHECK(subject<>${second.id} OR action NOT LIKE '%"applied"%')`,
    );
    try {
      await api("POST", endpoint, 500, owner, batch);
      assert.equal((await me()).lockedTheme, null);
      assert.equal(
        (await api("GET", "users", 200, owner))
          .json()
          .find((u: { id: number }) => u.id === second.id).lockedTheme,
        null,
      );
      assert.ok(!(await api("GET", "audit", 200, owner)).body.includes("applied"));
    } finally {
      await reopened.query("ALTER TABLE audit DROP CONSTRAINT test_batch");
    }
    const result = await api("POST", endpoint, 200, owner, batch);
    assert.ok(!result.body.includes("password"));
    assert.deepEqual(
      result.json().map((r: { lockedTheme: string }) => r.lockedTheme),
      ["oled", "oled"],
    );
    const events = (await api("GET", "audit", 200, owner)).json().slice(0, 2);
    assert.deepEqual(
      events.map((e: { username: string }) => e.username),
      [second.username, user.username],
    );
    assert.match(events[0].description, /Lock to OLED/);
    assert.equal((await me()).theme, "oled");
    assert.equal((await me()).preferredTheme, "light");
    await api("PUT", "settings/appearance", 403, again, { theme: "dark" });
    const preference = { name: "Reading", mode: "preference", theme: "oled" };
    const changed = (await api("PUT", path, 200, owner, { ...preference, revision: 1 })).json();
    assert.equal(changed.revision, 2);
    assert.equal((await me()).lockedTheme, "oled");
    await api("PUT", path, 409, owner, { ...night, revision: 1 });
    await api("POST", endpoint, 409, owner, batch);
    await api("DELETE", `${path}?revision=1`, 409, owner);
    await api("POST", endpoint, 200, owner, { members, revision: 2 });
    assert.equal((await me()).preferredTheme, "oled");
    assert.equal((await me()).lockedTheme, "oled");
    await api("PUT", path, 200, owner, { ...night, theme: null, revision: 2 });
    await api("POST", endpoint, 200, owner, { members, revision: 3 });
    assert.equal((await me()).theme, "oled");
    assert.equal((await me()).lockedTheme, null);
    await api("DELETE", `${path}?revision=3`, 204, owner);
    await api("POST", endpoint, 409, owner, { members, revision: 3 });
    assert.equal((await me()).theme, "oled");
    await api("PUT", "settings/appearance", 200, again, { theme: "light" });
  });
  await t.test(
    "copying a preference checks the source and preserves target policy and devices",
    async () => {
      const sourcePath = `${policy}/appearance/copy`;
      const me = async () => (await api("GET", "me", 200, again)).json();
      const adminId = (await api("GET", "me", 200, owner)).json().id;
      const target = (
        await api("POST", "users", 201, owner, {
          newProfile: {},
          username: "copy-target",
          password: token(),
        })
      ).json();
      const targetPath = `users/${target.id}`;
      const request = { members: [target.id], preferredTheme: "light" };
      await api("POST", sourcePath, 403, again, request);
      await api("POST", sourcePath, 400, owner, { ...request, lockedTheme: "dark" });
      await api("POST", sourcePath, 400, owner, { ...request, members: [user.id] });
      await api("POST", sourcePath, 404, owner, { ...request, members: [target.id, adminId] });
      await api("POST", `users/${adminId}/appearance/copy`, 404, owner, request);
      await api("POST", sourcePath, 409, owner, { ...request, preferredTheme: null });
      await api("PUT", `${targetPath}/appearance`, 200, owner, { lockedTheme: "oled" });
      await api("PUT", "settings/device/appearance", 404, again, { theme: "dark" });
      const [changed] = (await api("POST", sourcePath, 200, owner, request)).json();
      assert.equal(changed.preferredTheme, "light");
      assert.equal(changed.theme, "oled");
      assert.equal(changed.lockedTheme, "oled");
      assert.equal(changed.canImport, true);
      const [event] = (await api("GET", "audit", 200, owner)).json();
      assert.equal(event.username, target.username);
      assert.match(event.description, /Copied from member #.*Light/);
      const { id: groupId } = (
        await api("POST", "groups", 201, owner, { name: "Copy group", theme: "oled" })
      ).json();
      await api("PUT", `${policy}/group`, 200, owner, { groupId });
      await api("PUT", "settings/appearance", 200, again, { theme: null });
      await api("POST", sourcePath, 409, owner, request);
      await api("POST", `${targetPath}/appearance/copy`, 200, owner, {
        members: [user.id],
        preferredTheme: "light",
      });
      const copied = await me();
      assert.equal(copied.theme, "light");
      assert.equal(copied.preferredTheme, "light");
      assert.equal(copied.groupId, groupId);
      assert.equal(copied.lockedTheme, null);
      assert.equal(copied.canImport, false);
      await api("PUT", `${policy}/group`, 200, owner, { groupId: null });
      await api("PUT", "settings/appearance", 200, again, { theme: null });
      const [inherited] = (
        await api("POST", sourcePath, 200, owner, { ...request, preferredTheme: null })
      ).json();
      assert.equal(inherited.preferredTheme, null);
      assert.equal(inherited.lockedTheme, "oled");
      assert.equal(inherited.groupId, null);
      await api("PUT", "settings/appearance", 200, again, { theme: "light" });
      await api("DELETE", `groups/${groupId}`, 204, owner);
      assert.equal((await me()).theme, "light");
    },
  );
  await t.test(
    "account pages restrict access and filter and sort literal username matches",
    async () => {
      const page = "users/page";
      await api("GET", page, 401);
      await api("GET", page, 403, again);
      for (const param of [
        "page=0",
        "sort=password",
        "status=unknown",
        `q=${"a".repeat(49)}`,
        "admin=true",
      ])
        await api("GET", `${page}?${param}`, 400, owner);
      await reopened.query(`INSERT INTO accounts(username,password,disabled,can_import,locked_theme)
      SELECT 'page_'||n,'private-test-value',n%2=0,n<>11,CASE WHEN n=12 THEN 'oled' END
      FROM generate_series(10,22) n`);
      const url = `${page}?q=PAGE_`;
      const results = async (params = "") => (await api("GET", url + params, 200, owner)).json();
      const first = await results();
      assert.equal(first.total, 13);
      assert.equal(first.items.length, 10);
      assert.equal(first.items[0].username, "page_22");
      assert.ok(!JSON.stringify(first).includes("private-test-value"));
      const next = await results("&page=2");
      assert.equal(next.page, 2);
      assert.equal(next.items.length, 3);
      assert.equal(next.items.at(-1).username, "page_10");
      assert.deepEqual(await results("&page=3"), first);
      assert.equal((await results("&sort=name")).items[0].username, "page_10");
      assert.equal((await results("&sort=reverse")).items[0].username, "page_22");
      assert.equal((await results("&sort=oldest")).items[0].username, "page_10");
      assert.equal((await results("&status=enabled")).total, 6);
      assert.equal((await results("&status=disabled")).total, 7);
      assert.equal((await results("&status=locked")).items[0].username, "page_12");
      assert.equal((await results("&status=restricted")).items[0].username, "page_11");
      assert.deepEqual(await results("%25"), { items: [], total: 0, page: 1 });
    },
  );
  const tokens = (res: Awaited<ReturnType<typeof api>>) => {
    const access = res.cookies.find((c) => c.name === "nuvora");
    const refresh = res.cookies.find((c) => c.name === "nuvora_refresh");
    assert.ok(access?.httpOnly && refresh?.httpOnly);
    assert.equal(refresh.path, "/api");
    assert.equal(access.maxAge, 900);
    assert.ok(refresh.maxAge && refresh.maxAge <= 43200);
    assert.notEqual(access.value, refresh.value);
    return {
      access: access.value,
      refresh: refresh.value,
      cookie: `nuvora=${access.value}; nuvora_refresh=${refresh.value}`,
    };
  };
  await t.test("members can name only active devices on their account", async () => {
    const list = async () => (await api("GET", "devices", 200, again)).json();
    const current = (await list()).find((d: { current: boolean }) => d.current);
    const path = `devices/${current.id}/name`;
    assert.equal(current.name, null);
    const change = { name: "Küche TV" };
    await api("PUT", path, 401, "", change);
    await api("PUT", path, 404, owner, change);
    for (const name of ["", " ", "a".repeat(49), "TV\nThis device", "A\u202eB", 3])
      await api("PUT", path, 400, again, { name });
    await api("PUT", path, 400, again, { ...change, account: 1 });
    assert.deepEqual((await api("PUT", path, 200, again, change)).json(), change);
    const renamed = (await api("GET", `${policy}/devices`, 200, owner))
      .json()
      .find((d: { id: number }) => d.id === current.id);
    assert.equal(renamed.name, change.name);
    assert.equal(renamed.device, current.device);
    await api("PUT", path, 200, again, { name: null });
    assert.equal((await list()).find((d: { current: boolean }) => d.current).name, null);
  });
  await t.test(
    "rotation preserves the device and deadline and revokes the family on replay",
    async () => {
      const first = tokens(await api("POST", "login", 200, "", credentials));
      const [device] = await reopened.query<{ id: number; expires: Date; refresh_digest: string }>(
        "UPDATE sessions SET access_expires=now()-interval '1 second' WHERE digest=$1 RETURNING id,expires,refresh_digest",
        [digest(first.access)],
      );
      assert.ok(device);
      assert.equal(device.refresh_digest, digest(first.refresh));
      const namePath = `devices/${device.id}/name`;
      await api("PUT", namePath, 200, again, { name: "Guest room" });
      const expired = await api("GET", "me", 401, first.cookie);
      assert.equal(expired.headers["x-nuvora-renew"], "1");
      await api("POST", "refresh", 401, `nuvora=${first.access}`);
      const next = tokens(await api("POST", "refresh", 204, first.cookie));
      assert.notEqual(next.access, first.access);
      assert.notEqual(next.refresh, first.refresh);
      const latest = tokens(await api("POST", "refresh", 204, next.cookie));
      await api("GET", "me", 401, next.cookie);
      const rows = await reopened.query("SELECT id,expires,name FROM sessions WHERE digest=$1", [
        digest(latest.access),
      ]);
      assert.deepEqual(rows, [{ id: device.id, expires: device.expires, name: "Guest room" }]);
      const pending = (await api("POST", "pairing", 200, latest.cookie)).json();
      await api("POST", "refresh", 401, first.cookie);
      await api("POST", "refresh", 401, latest.cookie);
      await api("PUT", namePath, 404, again, { name: "Gone" });
      await api("GET", "me", 401, latest.cookie);
      await api("POST", "pairing/redeem", 401, "", pending);
      await api("GET", "me", 200, again);
      assert.deepEqual(
        await reopened.query("SELECT device FROM used_refresh WHERE device=$1", [device.id]),
        [],
      );
    },
  );
  await t.test("a stale browser tab cannot submit a change for another account", async () => {
    const result = await app.inject({
      method: "PUT",
      url: "/api/settings/appearance",
      payload: { theme: "oled" },
      headers: { "x-nuvora": "1", "x-nuvora-account": String(user.id), cookie: owner },
    });
    assert.equal(result.statusCode, 401);
    assert.equal(result.headers["x-nuvora-renew"], undefined);
    assert.equal((await api("GET", "me", 200, owner)).json().theme, "dark");
  });
  await t.test("two simultaneous exchanges cannot leave a replayed session active", async () => {
    const code = (await api("POST", "pairing", 200, again)).json();
    const first = tokens(await api("POST", "pairing/redeem", 200, "", code));
    const exchange = () =>
      app.inject({
        method: "POST",
        url: "/api/refresh",
        headers: { "x-nuvora": "1", cookie: first.cookie },
      });
    const responses = await Promise.all([exchange(), exchange()]);
    assert.deepEqual(responses.map((r) => r.statusCode).sort(), [204, 401]);
    const success = responses.find((r) => r.statusCode === 204);
    assert.ok(success);
    await api("GET", "me", 401, tokens(success).cookie);
  });
  await t.test("expiry, logout and remote revocation block refresh", async () => {
    for (const action of ["expire", "logout", "revoke"]) {
      const code = (await api("POST", "pairing", 200, again)).json();
      const session = tokens(await api("POST", "pairing/redeem", 200, "", code));
      if (action === "expire")
        await reopened.query("UPDATE sessions SET expires=now() WHERE digest=$1", [
          digest(session.access),
        ]);
      else if (action === "logout") {
        const response = await api("POST", "logout", 204, `nuvora_refresh=${session.refresh}`);
        assert.equal(response.cookies.filter((c) => c.maxAge === 0).length, 2);
      } else {
        const device = (await api("GET", "devices", 200, session.cookie))
          .json()
          .find((d: { current: boolean }) => d.current);
        await api("DELETE", `devices/${device.id}`, 204, again);
      }
      await api("POST", "refresh", 401, session.cookie);
      await api("GET", "me", 401, session.cookie);
    }
  });
  await t.test(
    "administrator revocation is scoped, audited and invalidates one session",
    async () => {
      const list = `${policy}/devices`;
      const code = (await api("POST", "pairing", 200, again)).json();
      const target = tokens(await api("POST", "pairing/redeem", 200, "", code));
      const pending = (await api("POST", "pairing", 200, target.cookie)).json();
      const { id } = (await api("GET", "devices", 200, target.cookie))
        .json()
        .find((d: { current: boolean }) => d.current);
      const path = `${list}/${id}`;
      const other = (
        await api("POST", "users", 201, owner, {
          newProfile: {},
          username: "guest",
          password: token(),
        })
      ).json();
      const adminId = (await api("GET", "me", 200, owner)).json().id;
      const ownerSession = (await api("GET", "devices", 200, owner))
        .json()
        .find((d: { current: boolean }) => d.current);
      await api("GET", list, 401);
      await api("GET", list, 403, again);
      await api("DELETE", path, 403, again);
      await api("DELETE", `${list}/0`, 400, owner);
      await api("GET", `users/${adminId}/devices`, 404, owner);
      await api("DELETE", `users/${adminId}/devices/${ownerSession.id}`, 404, owner);
      await api("DELETE", `${list}/${ownerSession.id}`, 404, owner);
      await api("DELETE", `users/${other.id}/devices/${id}`, 404, owner);
      assert.deepEqual((await api("GET", `users/${other.id}/devices`, 200, owner)).json(), []);
      const rows = (await api("GET", list, 200, owner)).json();
      const active = rows.find((d: { id: number }) => d.id === id);
      assert.deepEqual(Object.keys(active).sort(), [
        "activePlaybacks",
        "client",
        "device",
        "expires",
        "id",
        "lastPlaybackId",
        "name",
        "reminder",
        "reported",
        "started",
      ]);
      assert.equal(active.activePlaybacks, 0);
      assert.equal(active.lastPlaybackId, null);
      assert.ok(Date.parse(active.expires) > Date.parse(active.started));
      await api("GET", "me", 200, target.cookie);
      await api("DELETE", path, 204, owner);
      await api("DELETE", path, 404, owner);
      await api("GET", "me", 401, target.cookie);
      // Simulate the revoked device renewing from a separate network.
      const renewal = await app.inject({
        method: "POST",
        url: "/api/refresh",
        remoteAddress: "192.0.2.1",
        headers: { "x-nuvora": "1", cookie: target.cookie },
      });
      assert.equal(renewal.statusCode, 401);
      await api("POST", "pairing/redeem", 401, "", pending);
      await api("GET", "me", 200, again);
      assert.equal((await api("GET", list, 200, owner)).json().length, rows.length - 1);
      const [event] = (await api("GET", "audit", 200, owner)).json();
      assert.equal(event.username, user.username);
      assert.deepEqual(JSON.parse(event.action), { action: "device_revoked", device: id });
    },
  );
  await t.test("stopping reviewed players is atomic, scoped and preserves the login", async () => {
    await api("PUT", limitPath, 200, owner, { playbackLimit: null });
    const device = (await api("GET", "devices", 200, again))
      .json()
      .find((d: { current: boolean }) => d.current);
    const path = `${policy}/devices/${device.id}/stop-playback`;
    const one = (await api("POST", start, 201, again)).json().playbackId;
    const stale = { activePlaybacks: 1, lastPlaybackId: one };
    await api("POST", path, 401, "", stale);
    await api("POST", path, 403, again, stale);
    await api("POST", path, 400, owner, { ...stale, activePlaybacks: 0 });
    await api("POST", path, 400, owner, { ...stale, lastPlaybackId: "1" });
    await api("POST", `users/2147483647/devices/${device.id}/stop-playback`, 404, owner, stale);
    await api("DELETE", `playback/${one}`, 204, again);
    const next = (await api("POST", start, 201, again)).json().playbackId;
    await api("POST", path, 409, owner, stale);
    await api("PUT", `playback/${next}`, 204, again);
    const last = (await api("POST", start, 201, again)).json().playbackId;
    const rows = await api("GET", `${policy}/devices`, 200, owner);
    assert.doesNotMatch(rows.body, /secret|media.invalid|Demo movie|digest/);
    const selected = rows.json().find((d: { id: number }) => d.id === device.id);
    assert.equal(selected.activePlaybacks, 2);
    assert.equal(selected.lastPlaybackId, last);
    await api("POST", path, 409, owner, { activePlaybacks: 1, lastPlaybackId: last });
    await api("POST", path, 204, owner, { activePlaybacks: 2, lastPlaybackId: last });
    await api("GET", "me", 200, again);
    for (const id of [next, last]) await api("PUT", `playback/${id}`, 404, again);
    const event = (await api("GET", "audit", 200, owner)).json()[0];
    assert.equal(event.description, `Stopped 2 players on device #${device.id}`);
    assert.equal(event.username, user.username);
  });
  await t.test("audit history is owner-only, redacted and stable across pages", async () => {
    await api("GET", "audit", 401);
    await api("GET", "audit", 403, again);
    await api("GET", "audit?before=0", 400, owner);
    assert.deepEqual((await api("GET", "audit?before=1", 200, owner)).json(), []);
    const previous = (await api("GET", "audit", 200, owner)).json();
    assert.equal(previous[0].actor, "owner");
    assert.equal(previous[0].target, "member");
    assert.match(previous[0].description, /^Stopped 2 players on device #/);
    assert.ok(
      previous.some((item: { description: string }) =>
        item.description.startsWith("Revoked device #"),
      ),
    );
    assert.ok(previous.every((item: { action: string }) => item.action !== "unknown"));
    const secret = token();
    const adminId = (await api("GET", "me", 200, owner)).json().id;
    await reopened.query(
      "INSERT INTO audit(actor,action,subject) SELECT $1,'created',$2 FROM generate_series(1,48)",
      [adminId, user.id],
    );
    for (const action of [secret, JSON.stringify({ lockedTheme: "dark", secret })])
      await reopened.query("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
        adminId,
        action,
        user.id,
      ]);
    const page = await api("GET", "audit", 200, owner);
    assert.ok(!page.body.includes(secret));
    assert.equal(page.json().length, 50);
    assert.equal(page.json()[0].action, "unknown");
    assert.equal(page.json()[1].action, "unknown");
    const cursor = page.json().at(-1).id;
    await reopened.query("INSERT INTO audit(actor,action,subject) VALUES($1,'created',$2)", [
      adminId,
      user.id,
    ]);
    assert.deepEqual((await api("GET", `audit?before=${cursor}`, 200, owner)).json(), previous);
  });
  await t.test(
    "signing out other devices checks the complete review and preserves the caller",
    async () => {
      const path = "devices/sign-out-others";
      const list = async () => (await api("GET", "devices", 200, again)).json();
      const snapshot = async () => {
        const rows = await list();
        const review = rows.find((row: { current: boolean }) => row.current).signOutReview;
        assert.match(review, /^[a-f0-9]{64}$/);
        assert.equal(rows.filter((row: { signOutReview?: string }) => row.signOutReview).length, 1);
        return { review };
      };
      // Keep these synthetic devices on a separate authentication rate-limit bucket.
      const post = (route: string, status: number, cookie: string, payload?: object) =>
        api("POST", route, status, cookie, payload, undefined, "192.0.2.41");
      const join = async () => tokens(await post("login", 200, "", credentials));

      const other = await join();
      const initial = await snapshot();
      await post(path, 401, "", initial);
      await post(path, 400, again, {});
      await post(path, 400, again, { ...initial, account: user.id });
      await post(path, 409, owner, initial);
      await post(path, 409, other.cookie, initial);
      assert.doesNotMatch(
        (await api("GET", `${policy}/devices`, 200, owner)).body,
        /signOutReview/,
      );

      const otherId = (await api("GET", "devices", 200, other.cookie))
        .json()
        .find((row: { current: boolean }) => row.current).id;
      await api("PUT", `devices/${otherId}/name`, 200, again, { name: "Kitchen" });
      await post(path, 409, again, initial);
      const beforeJoin = await snapshot();
      const guest = await join();
      await post(path, 409, again, beforeJoin);
      await api("GET", "me", 200, guest.cookie);

      const currentCode = (await post("pairing", 200, again)).json();
      const remoteCode = (await post("pairing", 200, other.cookie)).json();
      const play = async (cookie: string) => (await post(start, 201, cookie)).json().playbackId;
      const one = await play(other.cookie);
      const playing = await snapshot();
      await api("DELETE", `playback/${one}`, 204, other.cookie);
      const next = await play(other.cookie);
      await post(path, 409, again, playing);
      await api("PUT", `playback/${next}`, 204, other.cookie);
      assert.ok((await post("pairing/status", 200, other.cookie, remoteCode)).json().remaining > 0);
      const ready = await snapshot();
      const mine = await play(again);
      const renewed = tokens(await post("refresh", 204, other.cookie));
      await post(path, 204, again, ready);
      assert.equal((await list()).length, 1);
      assert.equal((await list())[0].signOutReview, undefined);
      await post(path, 409, again, ready);
      await api("PUT", `playback/${mine}`, 204, again);
      await api("DELETE", `playback/${mine}`, 204, again);
      assert.ok((await post("pairing/status", 200, again, currentCode)).json().remaining > 0);
      await post("pairing/redeem", 401, "", remoteCode);
      for (const device of [renewed, guest]) {
        await api("GET", "me", 401, device.cookie);
        await post("refresh", 401, device.cookie);
      }
      assert.deepEqual(await reopened.query("SELECT id FROM playbacks WHERE id=$1", [next]), []);
      assert.deepEqual(
        await reopened.query("SELECT device FROM used_refresh WHERE device=$1", [otherId]),
        [],
      );
      await api("GET", "me", 200, owner);

      // Either ordering is valid. A sign-in absent from the review must always survive.
      const target = await join();
      const race = await snapshot();
      const [newSession, result] = await Promise.all([
        join(),
        app.inject({
          method: "POST",
          url: `/api/${path}`,
          headers: { "x-nuvora": "1", cookie: again },
          payload: race,
        }),
      ]);
      assert.ok([204, 409].includes(result.statusCode));
      await api("GET", "me", 200, newSession.cookie);
      await api("GET", "me", result.statusCode === 204 ? 401 : 200, target.cookie);
      await post(path, 204, again, await snapshot());
    },
  );

  await t.test(
    "password reset reauthenticates the owner and revokes devices and pairing codes",
    async () => {
      const endpoint = `${policy}/password`;
      const reset = { adminPassword: admin.password, newPassword: token() };
      const paired = await auth(credentials);
      const pending = (await api("POST", "pairing", 200, again)).json();
      const adminId = (await api("GET", "me", 200, owner)).json().id;
      await api("PUT", endpoint, 401, "", reset);
      await api("PUT", endpoint, 403, again, reset);
      await api("PUT", endpoint, 400, owner, { ...reset, newPassword: "short" });
      await api("PUT", endpoint, 400, owner, { ...reset, newPassword: admin.password });
      await api("PUT", endpoint, 403, owner, { ...reset, adminPassword: token() });
      await api("PUT", `users/${adminId}/password`, 404, owner, reset);
      await api("GET", "me", 200, again);
      // Finish a real reset after login verifies the old password, before session issuance.
      {
        // Queue the reset, then the verified login, behind the same locked account.
        // PostgreSQL rechecks the password predicate when each waiter wakes.
        const pendingRequests: Promise<unknown>[] = [];
        try {
          await reopened.transaction(async (q) => {
            await q("SELECT id FROM accounts WHERE id=$1 FOR UPDATE", [user.id]);
            const waitForLock = async (prefix: string) => {
              for (let i = 0; i < 500; i++) {
                const waiting = await reopened.query(
                  "SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE $1",
                  [prefix + "%"],
                );
                if (waiting.length) return;
                await new Promise((resolve) => setTimeout(resolve, 20));
              }
              assert.fail("Account operation did not wait for the fixture lock");
            };
            pendingRequests.push(api("PUT", endpoint, 204, owner, reset));
            await waitForLock("UPDATE accounts SET password=");
            pendingRequests.push(api("POST", "login", 401, "", credentials));
            await waitForLock("SELECT device_limit,admin FROM accounts");
          });
        } finally {
          await Promise.all(pendingRequests);
        }
      }
      await api("GET", "me", 401, again);
      await api("GET", "me", 401, paired);
      await api("POST", "pairing/redeem", 401, "", pending);
      await api("POST", "login", 401, "", credentials);
      const replacement = await auth({ ...credentials, password: reset.newPassword });
      assert.equal((await api("GET", media, 200, replacement)).json().seconds, 10);
      const audit = await api("GET", "audit", 200, owner);
      assert.equal(audit.json()[0].action, "password_reset");
      assert.equal(audit.json()[0].username, user.username);
      assert.ok(!audit.body.includes(reset.newPassword) && !audit.body.includes(admin.password));
    },
  );
  const recovered = { username: admin.username, password: token() };
  const incoming = { username: "another", password: token() };
  await t.test(
    "local owner recovery preserves media and member access and revokes owner codes",
    async () => {
      const member = incoming;
      await api("POST", "users", 201, owner, { ...member, newProfile: {} });
      const memberSession = await auth(member);
      const before = (await api("GET", "devices", 200, owner)).json();
      assert.ok(before.length > 0);
      const pending = (await api("POST", "pairing", 200, owner)).json();
      await api("POST", "playlist", 200, owner, playlist);
      const item = (await api("GET", "library?kind=vod", 200, owner)).json().items[0];
      const account = recovered;
      await app.close();
      function recover(username: string, confirmation: string, status: number) {
        const result = spawnSync(serverBinary(), ["recover-owner", username], {
          env: { ...process.env, NUVORA_HOME: dir, NUVORA_DATABASE_URL: url },
          input: `${account.password}\n${confirmation}\n`,
          encoding: "utf8",
          timeout: 20000,
        });
        assert.ifError(result.error);
        assert.ok(!result.output.join("").includes(account.password));
        assert.equal(result.status, status, result.stderr);
        return result.stderr;
      }
      assert.match(recover(admin.username, token(), 1), /matching passwords/);
      assert.match(recover(member.username, account.password, 1), /No matching active owner/);
      recover(admin.username, account.password, 0);
      app = await server(await connect(join(dir, "database"), url));
      await api("GET", "me", 401, owner);
      await api("GET", "me", 200, memberSession);
      await api("POST", "pairing/redeem", 401, "", pending);
      await api("POST", "login", 401, "", admin);
      const fresh = await auth(account);
      assert.match(
        (await api("POST", `media/${item.id}/playback`, 201, fresh)).json().url,
        /secret=hidden/,
      );
      const [recovery] = (await api("GET", "audit", 200, fresh)).json();
      assert.equal(recovery.action, "owner_recovery");
      assert.equal(recovery.actor, null);
      assert.equal(
        (await api("GET", "users", 200, fresh))
          .json()
          .filter((user: { admin: boolean }) => user.admin).length,
        1,
      );
    },
  );
  await t.test(
    "owner transfer verifies both roles, rolls back failures and preserves libraries",
    async () => {
      const owner = await auth(recovered);
      const recipient = await auth(incoming);
      const target = (await api("GET", "me", 200, recipient)).json().id;
      const pending = (await api("POST", "pairing", 200, recipient)).json();
      await api("POST", "playlist", 200, recipient, playlist);
      await api("PUT", policy, 200, owner, { disabled: true, canImport: false });
      await api("PUT", `users/${target}/appearance`, 200, owner, { lockedTheme: "oled" });
      await api("PUT", `users/${target}/playback-limit`, 200, owner, { playbackLimit: 1 });
      await api("PUT", `users/${target}/device-limit`, 200, owner, { deviceLimit: 1 });
      await api("PUT", `users/${target}`, 200, owner, { disabled: false, canImport: false });
      await app.close();
      const nextPassword = token();
      const transfer = (name: string, confirm: string, password: string, expected: number) => {
        const result = spawnSync(serverBinary(), ["transfer-owner", admin.username, name], {
          env: { ...process.env, NUVORA_HOME: dir, NUVORA_DATABASE_URL: url },
          input: [confirm, password, password, ""].join("\n"),
          encoding: "utf8",
          timeout: 20000,
        });
        assert.ifError(result.error);
        for (const value of [password, confirm]) assert.ok(!result.output.join("").includes(value));
        assert.equal(result.status, expected, result.stderr);
        return result.stderr;
      };
      assert.match(transfer(incoming.username, token(), nextPassword, 1), /verification failed/);
      assert.match(
        transfer(credentials.username, recovered.password, nextPassword, 1),
        /active regular user/,
      );
      assert.match(
        transfer(incoming.username, recovered.password, incoming.password, 1),
        /fresh password/,
      );
      // Fail the last write in a disposable database to exercise a full rollback.
      const path = join(dir, "database");
      const failAudit = await connect(path, url);
      await failAudit.query(
        "ALTER TABLE audit ADD CONSTRAINT test_abort CHECK(action<>'ownership_transfer')",
      );
      await failAudit.close();
      assert.match(
        transfer(incoming.username, recovered.password, nextPassword, 1),
        /Operation failed/,
      );
      const check = await connect(path, url);
      try {
        assert.deepEqual(await check.query("SELECT username FROM accounts WHERE admin"), [
          { username: "owner" },
        ]);
        assert.equal(
          (
            await check.query("SELECT 1 FROM sessions WHERE digest=$1", [
              digest(recipient.slice(7)),
            ])
          ).length,
          1,
        );
        await check.query("ALTER TABLE audit DROP CONSTRAINT test_abort");
      } finally {
        await check.close();
      }
      transfer(incoming.username, recovered.password, nextPassword, 0);
      app = await server(await connect(path, url));
      await api("GET", "me", 401, recipient);
      await api("GET", "me", 401, owner);
      await api("POST", "pairing/redeem", 401, "", pending);
      await api("POST", "login", 401, "", incoming);
      const fresh = await auth({ ...incoming, password: nextPassword });
      const former = await auth(recovered);
      await api("GET", "users", 403, former);
      const admins = (await api("GET", "users", 200, fresh))
        .json()
        .filter((user: { admin: boolean }) => user.admin);
      assert.equal(admins.length, 1);
      assert.equal(admins[0].id, target);
      assert.equal(admins[0].canImport, true);
      assert.equal(admins[0].lockedTheme, null);
      assert.equal(admins[0].deviceLimit, null);
      assert.equal(admins[0].playbackLimit, null);
      for (const cookie of [former, fresh])
        assert.equal((await api("GET", "library", 200, cookie)).json().items.length, 2);
      const event = (await api("GET", "audit", 200, fresh)).json()[0];
      assert.equal(event.action, "ownership_transfer");
      assert.equal(event.actor, "owner");
      await api("GET", "audit", 403, former);
      assert.equal(event.username, incoming.username);
    },
  );
});
