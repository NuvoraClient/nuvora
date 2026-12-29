import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import { gzipSync } from "node:zlib";

const origin = "http://127.0.0.1:8787";
let cookie = "";
async function call(
  path: string,
  payload?: unknown,
  status = 200,
  method = payload === undefined ? "GET" : "POST",
) {
  const response = await fetch(`${origin}/api/${path}`, {
    method,
    headers: { cookie, "x-nuvora": "1", "content-type": "application/json" },
    body: JSON.stringify(payload),
  });
  assert.equal(response.status, status, `${path} returned ${response.status}`);
  if (path === "login") cookie = response.headers.getSetCookie()[0]?.split(";")[0] ?? "";
  return status === 204 ? null : response.json();
}
const user = { username: "viewer", password: randomBytes(32).toString("hex") };
await call("setup", { ...user, code: process.env.NUVORA_SETUP_CODE }, 201);
await call("login", user);
const profile = (await call("me")).profileId;
const endpoint = {
  url: `smb://${process.env.NUVORA_SMB_TEST_HOST}/Films`,
  username: "viewer",
  password: "fixture9",
};
const service = { kind: "smb", label: "Films", lan: true, hours: 0, profiles: [profile], endpoint };
const base = "admin/connections";
const saved = await call(base, service);
const path = `${base}/${saved.id}`;
assert.deepEqual(await call(`${path}/test`, {}), { reachable: true });
assert.deepEqual(await call(`${path}/refresh`, {}), { ok: true });
const library = async () => (await call("library?kind=vod")).items;
const items = await library();
assert.equal(items.length, 2);
const entry = items.find((row: { title: string }) => row.title === "clip.mp4");
const large = items.find((row: { title: string }) => row.title === "large.mkv");
assert.ok(large);
assert.equal(entry.title, "clip.mp4");
await call(`${path}/refresh`, {});
assert.deepEqual(
  (await library()).map((row: { id: number }) => row.id),
  items.map((row: { id: number }) => row.id),
);
const play = await call(`media/${entry.id}/playback`, {}, 201);
assert.ok(!JSON.stringify(play).includes("smb"));
assert.equal(new URL(play.url).origin, origin);
const read = (range: string) => fetch(play.url, { headers: { range } });
const portion = await read("bytes=10-19");
assert.equal(portion.status, 206);
assert.equal(portion.headers.get("content-range"), "bytes 10-19/8192");
assert.equal((await portion.arrayBuffer()).byteLength, 10);
assert.equal((await (await read("bytes=-12")).arrayBuffer()).byteLength, 12);
assert.equal((await read("bytes=9000-")).status, 416);
assert.equal((await (await fetch(play.url)).arrayBuffer()).byteLength, 8192);
const movie = await call(`media/${large.id}/playback`, {}, 201);
const end = await fetch(movie.url, { headers: { range: "bytes=4294967296-" } });
assert.equal(end.status, 206);
assert.equal(end.headers.get("content-range"), "bytes 4294967296-4294967301/4294967302");
assert.equal(await end.text(), "nuvora");
const wide = await fetch(movie.url, { headers: { range: "bytes=-1048582" } });
assert.equal(wide.status, 206);
const bytes = Buffer.from(await wide.arrayBuffer());
assert.equal(bytes.length, 1048582);
assert.equal(bytes.subarray(-6).toString(), "nuvora");
assert.ok(bytes.subarray(0, -6).equals(Buffer.alloc(1048576)));
const openMovie = await fetch(movie.url, { signal: AbortSignal.timeout(20000) });
assert.equal(openMovie.status, 200);
assert.equal(openMovie.headers.get("content-length"), "4294967302");
const reader = openMovie.body!.getReader();
assert.ok((await reader.read()).value?.length);
await call(`connections/${saved.id}/enabled`, { enabled: false }, 200, "PUT");
// Let the server's live-grant timer run while the TCP consumer is paused.
await new Promise((resolve) => setTimeout(resolve, 4500));
await assert.rejects(async () => {
  let pending = 0;
  while (true) {
    const next = await reader.read();
    if (next.done) return;
    pending += next.value.length;
    assert.ok(pending < 64 * 1024 * 1024);
  }
}, /terminated|socket|network/i);
assert.equal((await fetch(movie.url)).status, 404);
assert.equal((await read("bytes=0-")).status, 404);
for (const url of [
  "smb://127.0.0.1/Films",
  "smb://169.254.1.1/Films",
  "smb://1.1.1.1/Films",
  endpoint.url,
]) {
  const bad = await call(base, {
    ...service,
    label: "Denied",
    endpoint: { ...endpoint, url, password: "incorrect" },
  });
  await call(`${base}/${bad.id}/test`, {}, 502);
}
console.log(
  "Signed private SMB, reimport, relay, byte ranges, revocation and denied addresses passed.",
);

const host = Object.values(networkInterfaces())
  .flat()
  .find((n) => n && !n.internal && n.family === "IPv4")?.address;
assert.ok(host);
const fixture = `http://${host}:8100`;
let valid = true;
let guideOk = true;
let guideTitle = "Morning &amp; Evening";
let requests = 0;
let episodes = 0;
let exportsRequested = 0;
let truncated = false;
let incomplete = false;
let created = 0;
const mac = "00:1A:79:01:02:03";
const server = createServer((req, res) => {
  const url = new URL(req.url ?? "/", fixture);
  const send = (data: string) => res.end(data);
  switch (url.pathname) {
    case "/portal.php": {
      const action = url.searchParams.get("action");
      if (req.headers.cookie !== `mac=${mac}`) break;
      if (action === "handshake") return send('{"js":{"token":"fixture-token"}}');
      if (req.headers.authorization !== "Bearer fixture-token") break;
      if (action === "get_profile")
        return send(JSON.stringify({ js: { status: 0, id: 123, mac } }));
      if (action === "get_genres") return send('{"js":[{"id":"1","title":"World"}]}');
      if (action === "get_all_channels") {
        const data = [
          { id: "57", tv_genre_id: "1", name: "Channel 57", cmd: "opaque command" },
          { id: "58", tv_genre_id: "1", name: "Blocked channel", cmd: "no", locked: true },
        ];
        return send(JSON.stringify({ js: { data, total_items: incomplete ? 3 : 2 } }));
      }
      if (action === "create_link" && url.searchParams.get("cmd") === "opaque command") {
        created++;
        return send(JSON.stringify({ js: { cmd: `ffmpeg ${fixture}/portal-media` } }));
      }
      break;
    }
    case "/portal-media":
      if (req.headers.cookie || req.headers.authorization) break;
      return send("portal stream");
    case "/get.php":
      exportsRequested++;
      return send("denied");
    case "/player_api.php": {
      const action = url.searchParams.get("action");
      if (url.searchParams.get("password") !== "demo") return send('{"user_info":{"auth":0}}');
      if (!action)
        return send(
          '{"user_info":{"auth":1,"status":"Active","allowed_output_formats":["ts","m3u8"]}}',
        );
      if (action.endsWith("_categories"))
        return send('[{"category_id":"2","category_name":"World"}]');
      if (action === "get_series_info" && url.searchParams.get("series_id") === "3") {
        episodes++;
        return send('{"episodes":{"1":[{"id":44,"episode_num":1,"title":"Pilot"}]}}');
      }
      if (action === "get_series")
        return send('[{"name":"Show","series_id":3,"category_id":2,"tmdb_id":123}]');
      if (action === "get_vod_streams")
        return send('[{"name":"Sample Movie","stream_id":9,"year":"2025","category_id":"2"}]');
      if (action === "get_live_streams") {
        res.write(
          '[{"name":"News","stream_id":1,"category_id":2,"epg_channel_id":"test.channel","meta":["foo,bar",{"a":"b"}]}',
        );
        return send(truncated ? "" : "]");
      }
      break;
    }
    case "/movie/viewer/demo/9.mp4":
      return send("movie");
    case "/xmltv.php":
    case "/guide.xml":
      return send(
        guideOk
          ? `<!DOCTYPE tv SYSTEM "xmltv.dtd"><tv><programme channel="test.channel" start="202612280100 +0100" stop="202612280200 +0100"><title>${guideTitle}</title><desc>Programme</desc><icon src="${fixture}/private/poster"/></programme></tv>`
          : "<tv><programme>",
      );
    case "/list.gz":
      requests++;
      res.setHeader("content-encoding", "gzip");
      return res.end(
        gzipSync(
          valid
            ? `#EXTM3U\n#EXTINF:3 tvg-logo="${fixture}/private/poster",Managed HLS\n${fixture}/private/secret.m3u8\n#EXTINF:3,Managed DASH\n${fixture}/private/secret.mpd\n#EXTINF:-1 tvg-id="test.channel",Test Channel\n${fixture}/live/test.ts\n`
            : "empty\n",
        ),
      );
    case "/private/secret.m3u8":
      return send('#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="secret.key"\n#EXTINF:1,\nsecret.ts\n');
    case "/private/secret.mpd":
      return send(
        '<MPD><BaseURL>data/</BaseURL><Period><AdaptationSet><Representation><SegmentTemplate media="secret-$Number$.m4s"/></Representation></AdaptationSet></Period></MPD>',
      );
    case "/private/poster":
      res.setHeader("content-type", "image/png");
      return send("poster");
    case "/private/secret.ts":
    case "/private/data/secret-42.m4s":
    case "/private/secret.key":
      return send("segment");
    case "/dav/":
      if (
        req.method !== "PROPFIND" ||
        req.headers.depth !== "1" ||
        req.headers.authorization !== `Basic ${Buffer.from("reader:demo").toString("base64")}`
      )
        break;
      res.statusCode = 207;
      return send(
        '<D:multistatus xmlns:D="DAV:"><D:response><D:href>/dav/Film%20One.mp4</D:href></D:response><D:response><D:href>/outside/secret.mp4</D:href></D:response></D:multistatus>',
      );
    case "/dav/Film%20One.mp4":
      if (req.headers.range !== "bytes=0-3" || !req.headers.authorization?.startsWith("Basic "))
        break;
      res.statusCode = 206;
      res.setHeader("content-type", "video/mp4");
      res.setHeader("content-range", "bytes 0-3/8");
      return send("film");
    case "/Users/AuthenticateByName":
      if (req.method !== "POST" || !req.headers.authorization?.startsWith("MediaBrowser ")) break;
      return send(JSON.stringify({ User: { Id: "media1" }, AccessToken: "privateToken" }));
    case "/Items":
      if (
        !req.headers.authorization?.includes('Token="privateToken"') ||
        url.searchParams.get("UserId") !== "media1"
      )
        break;
      return send(
        JSON.stringify({
          Items: [
            {
              Name: "Jellyfin movie",
              Id: "id1",
              Path: "privateToken",
              MediaStreams: [
                {
                  Type: "Video",
                  Width: 1920,
                  Height: 1080,
                  Codec: "HEVC",
                  RealFrameRate: "24000/1001",
                },
                { Type: "Audio", Channels: 6, Language: "ENG", Codec: "AAC", Url: "privateToken" },
              ],
            },
          ],
        }),
      );
    case "/Videos/id1/stream":
      if (!req.headers.authorization?.includes('Token="privateToken"')) break;
      return send("jelly");
    case "/library/sections":
      if (req.headers["x-plex-token"] !== "privateToken") break;
      return send('<MediaContainer><Directory key="1" title="Films"/></MediaContainer>');
    case "/library/sections/1/all":
      return send(
        '<MediaContainer><Video title="Plex movie" ratingKey="42"><Media><Part key="/library/parts/1/film.mp4"/></Media></Video></MediaContainer>',
      );
    case "/library/parts/1/film.mp4":
      if (req.headers["x-plex-token"] !== "privateToken") break;
      return send("plex");
    case "/addon/manifest.json":
      return send(
        JSON.stringify({
          id: "example.test",
          name: "Demo",
          version: "1.0.0",
          types: ["movie"],
          resources: ["catalog", "meta", "stream"],
          idPrefixes: ["tt"],
          catalogs: [
            { type: "movie", id: "films", extra: [{ name: "genre", options: ["Action"] }] },
          ],
          secret: "privateToken",
        }),
      );
    case "/addon/catalog/movie/films/genre=Action.json":
      return send(
        JSON.stringify({
          metas: [
            {
              type: "movie",
              name: "Film",
              id: "tt1234567",
              description: "privateToken",
              poster: `${fixture}/private/poster`,
            },
            { type: "series", name: "Skip this" },
          ],
        }),
      );
    case "/addon/stream/movie/tt1234567.json":
      return send(
        JSON.stringify({
          streams: [
            {
              name: "Watch",
              description: "token=privateToken",
              url: `${fixture}/addon/watch`,
              behaviorHints: {
                proxyHeaders: {
                  request: { "User-Agent": "FixturePlayer" },
                  response: { "Content-Type": "video/mp4" },
                },
              },
            },
            {
              url: `${fixture}/addon/unsafe`,
              behaviorHints: { proxyHeaders: { request: { Authorization: "secret" } } },
            },
            { name: "IP blocked", url: `${fixture}/addon/refused` },
          ],
        }),
      );
    case "/addon/watch":
      if (req.headers["user-agent"] !== "FixturePlayer") break;
      return send("approved");
    case "/3/configuration":
      return send("{}");
    case "/3/find/tt1234567":
      if (req.headers.authorization !== "Bearer privateToken") break;
      return send(
        JSON.stringify({
          movie_results: [
            { id: 23, overview: "A test", poster_path: "/test.jpg", unsafe: "privateToken" },
          ],
          tv_results: [],
        }),
      );
    case "/3/movie/23/images":
      return send(JSON.stringify({ id: 23, logos: [{ file_path: "/logo.png", iso_639_1: "en" }] }));
    case "/redirect":
      res.writeHead(302, { location: "http://127.0.0.1:8787/health" });
      return send("");
  }
  res.statusCode = 403;
  return send("");
});
await new Promise<void>((ok) => server.listen(8100, host, ok));
async function connect(kind: string, endpoint: object) {
  const record = await call(base, { ...service, kind, endpoint, label: kind });
  const path = `${base}/${record.id}`;
  await call(`${path}/test`, {});
  await call(`${path}/refresh`, {});
  return path;
}
async function open(title: string) {
  const item = (await library()).find((item: { title: string }) => item.title === title);
  assert.ok(item, title);
  const result = await call(`media/${item.id}/playback`, {}, 201);
  assert.ok(
    !JSON.stringify(result).includes(host ?? "") &&
      !JSON.stringify(result).includes("privateToken"),
  );
  return result;
}
const stop = (id: number) => call(`playback/${id}`, undefined, 204, "DELETE");
try {
  for (const [lan, url] of [
    [false, `${fixture}/list.gz`],
    [true, `${fixture}/redirect`],
  ] as const) {
    const { id } = await call(base, {
      ...service,
      kind: "m3u",
      label: "Denied feed",
      lan,
      endpoint: { url },
    });
    await call(`${base}/${id}/test`, {}, 502);
  }
  const feed = await connect("m3u", { url: `${fixture}/list.gz`, guide: `${fixture}/guide.xml` });
  const search = async () => (await call("guide/search?q=Morning")).items;
  const programme = (await search())[0];
  assert.equal(programme.title, "Morning & Evening");
  assert.equal(programme.start, Date.UTC(2026, 11, 28) / 1000);
  const guideArt = await call(`guide/artwork?media=${programme.id}&start=${programme.start}`);
  assert.equal(await (await fetch(guideArt.url)).text(), "poster");
  guideOk = false;
  await call(`${feed}/refresh`, {}, 502);
  assert.equal((await search())[0].title, programme.title);
  if (process.argv.includes("--schedule")) {
    const before = requests;
    guideTitle = "Morning Retry";
    guideOk = true;
    for (let i = 0; i < 80; i++) {
      if ((await search())[0]?.title === "Morning Retry") break;
      await new Promise((resolve) => setTimeout(resolve, 1000));
    }
    assert.equal((await search())[0]?.title, "Morning Retry");
    assert.equal(requests, before);
    console.log("Scheduled XMLTV retry published without refetching the catalog.");
  }
  valid = false;
  await call(`${feed}/refresh`, {}, 422);
  const found = (await library()).find((item: { title: string }) => item.title === "Managed HLS");
  const image = (await call("media-artwork", { ids: [found.id] })).items[0].url;
  assert.equal(new URL(image).origin, origin);
  const artwork = await fetch(image);
  assert.equal(artwork.headers.get("cache-control"), "private, max-age=300");
  assert.equal(await artwork.text(), "poster");
  const hls = await open("Managed HLS");
  const playlist = await (await fetch(hls.url)).text();
  assert.ok(!playlist.includes("secret") && !playlist.includes(host));
  const links = playlist.match(/http:\/\/[^"\n]+/g) ?? [];
  assert.equal(links.length, 2);
  for (const link of links) assert.equal(await (await fetch(link)).text(), "segment");
  await stop(hls.playbackId);
  assert.equal((await fetch(links[0] ?? "")).status, 404);
  const dash = await open("Managed DASH");
  const manifest = await (await fetch(dash.url)).text();
  assert.ok(!manifest.includes("secret") && !manifest.includes(host));
  const template = /media="([^"]+)"/.exec(manifest)?.[1];
  assert.ok(template);
  assert.ok(template?.includes("$Number$"));
  assert.equal(await (await fetch(template.replace("$Number$", "42"))).text(), "segment");
  assert.equal((await fetch(template.replace("$Number$", "abc"))).status, 404);
  await stop(dash.playbackId);
  await call(`${feed.replace("admin/", "")}/enabled`, { enabled: false }, 200, "PUT");
  assert.equal((await fetch(image)).status, 404);
  await connect("webdav", { url: `${fixture}/dav/`, username: "reader", password: "demo" });
  const film = await open("Film One.mp4");
  const partial = await fetch(film.url, { headers: { range: "bytes=0-3" } });
  assert.equal(partial.status, 206);
  assert.equal(partial.headers.get("content-range"), "bytes 0-3/8");
  assert.equal(await partial.text(), "film");
  await stop(film.playbackId);
  await connect("jellyfin", { url: fixture, username: "viewer", password: "demo" });
  const jellyItem = (await library()).find((v: { title: string }) => v.title === "Jellyfin movie");
  assert.deepEqual(await call(`media/${jellyItem.id}/tracks`), {
    video: { width: 1920, height: 1080, codec: "hevc", fps: 23.976 },
    audio: [{ channels: 6, language: "eng", codec: "aac" }],
  });
  const jelly = await open("Jellyfin movie");
  assert.equal(await (await fetch(jelly.url)).text(), "jelly");
  await stop(jelly.playbackId);
  await connect("plex", { url: fixture, key: "privateToken" });
  const plex = await open("Plex movie");
  assert.equal(await (await fetch(plex.url)).text(), "plex");
  await stop(plex.playbackId);
  guideOk = true;
  const xtream = { url: fixture, username: "viewer", password: "demo" };
  const deny = await call(base, {
    ...service,
    kind: "xtream",
    endpoint: { ...xtream, password: "wrong" },
  });
  await call(`${base}/${deny.id}/test`, {}, 502);
  await call(`${base}/${deny.id}/refresh`, {}, 502);
  assert.equal(exportsRequested, 0);
  const xtreamPath = await connect("xtream", xtream);
  const list = (await call("playlists")).find(
    (list: { connectionKind: string }) => list.connectionKind === "xtream",
  );
  const showPath = `playlists/${list.id}/shows`;
  assert.equal((await call(`${showPath}?kind=episode`)).items[0].ref, "3");
  const expand = () => call(`${showPath}/3/episodes`, {});
  assert.deepEqual(await Promise.all([expand(), expand()]), [{ episodes: 1 }, { episodes: 1 }]);
  assert.equal(episodes, 1);
  assert.equal((await call("library?kind=episode")).items[0].title, "Show S01E01 Pilot");
  truncated = true;
  await call(`${xtreamPath}/refresh`, {}, 502);
  const movie = await open("Sample Movie (2025)");
  assert.equal(await (await fetch(movie.url)).text(), "movie");
  await stop(movie.playbackId);
  await connect("stalker", { url: `${fixture}/portal.php`, mac });
  const live = (await call("library?kind=live")).items;
  assert.ok(!live.some((i: { title: string }) => i.title === "Blocked channel"));
  const station = live.find((i: { title: string }) => i.title === "Channel 57");
  assert.ok(station);
  const start = `media/${station.id}/playback`;
  incomplete = true;
  await call(start, {}, 502);
  assert.equal(created, 0);
  incomplete = false;
  const stream = await call(start, {}, 201);
  assert.equal(stream.recordable, true);
  assert.equal(stream.connections, 1);
  assert.equal(created, 1);
  assert.ok(!JSON.stringify(stream).includes(mac));
  assert.equal(await (await fetch(stream.url)).text(), "portal stream");
  await stop(stream.playbackId);
  const metadata = await call(base, {
    ...service,
    kind: "metadata",
    endpoint: { url: fixture, key: "privateToken" },
  });
  await call(`${base}/${metadata.id}/test`, {});
  assert.deepEqual(await call("metadata/tt1234567?type=movie"), {
    available: true,
    movie: {
      id: 23,
      overview: "A test",
      poster_path: "/test.jpg",
      logo: "https://image.tmdb.org/t/p/w500/logo.png",
    },
  });
  await call("metadata/invalid", undefined, 404);
  assert.deepEqual(await call("metadata/tt1234567?type=series"), { available: false });
  const addonEndpoint = { url: `${fixture}/addon/manifest.json`, key: "privateToken" };
  const preview = await call(`${base}/inspect-addon`, { endpoint: addonEndpoint, lan: true });
  assert.equal(preview.name, "Demo");
  assert.ok(!JSON.stringify(preview).includes("privateToken"));
  const addon = await call(base, { ...service, kind: "addon", endpoint: addonEndpoint });
  const root = `connections/${addon.id}`;
  const target = `${root}/addon`;
  assert.deepEqual(await call(`admin/setting-sources/${addon.id}`), {
    meta: true,
    movie: true,
    series: false,
  });
  assert.equal((await call(target, { resource: "manifest" })).catalogs.length, 1);
  const catalog = { resource: "catalog", type: "movie", id: "films" };
  await call(target, { ...catalog, extra: { genre: "Other" } }, 404);
  const result = await call(target, { ...catalog, extra: { genre: "Action" } });
  assert.equal(result.metas.length, 1);
  assert.ok(!JSON.stringify(result).includes("privateToken"));
  const query = { resource: "stream", type: "movie", id: "tt1234567" };
  await call(target, { ...query, id: "wrong" }, 404);
  const streams = await call(target, query);
  assert.ok(!JSON.stringify(streams).includes("privateToken"));
  assert.equal(streams.streams[1].unsupported, "Unsupported stream or headers");
  assert.equal(streams.streams[2].unsupported, "Provider blocked this IP address");
  const selection = { selection: streams.streams[0].selection };
  const chosen = await call("connections/playback", selection, 201);
  const video = await fetch(chosen.url);
  assert.equal(video.headers.get("content-type"), "video/mp4");
  assert.equal(await video.text(), "approved");
  await stop(chosen.playbackId);
  assert.equal(
    (await call(`${root}/streams`, { type: "movie", video: query.id })).items[0].label,
    "Watch",
  );
  await call(`${root}/addon-hidden`, { revision: 1, hidden: ["movie"] }, 200, "PUT");
  await call("connections/playback", selection, 404);
  await call(target, query, 404);
  console.log(
    "Addon manifest, catalogs, protected labels, relay headers, playback and hidden capability checks passed.",
  );
  console.log(
    "Portal registration, channel restrictions, late count checks and anonymous relay passed.",
  );
  console.log(
    "Xtream account rejection, streamed catalogs, truncation and concurrent episode requests passed.",
  );
  console.log(
    "Managed gzip import, failed replacement, HLS, DASH, WebDAV, Jellyfin and Plex passed.",
  );
} finally {
  server.close();
}
