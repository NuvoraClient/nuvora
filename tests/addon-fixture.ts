import assert from "node:assert/strict";
import type { IncomingMessage, ServerResponse } from "node:http";

export function addonFixture(req: IncomingMessage, res: ServerResponse, adaptive = false) {
  const path = req.url ?? "";
  if (!path.startsWith("/addon/")) return false;
  assert.ok(!req.headers.cookie && !req.headers.authorization && !req.headers["x-nuvora"]);
  const origin = `https://${req.headers.host}`;
  const [, , name, ...remaining] = path.split("/");
  const route = remaining.join("/");
  const send = (value: unknown) =>
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(value));
  const title = { id: "test:7", type: "movie", name: "Aurora" };
  if (name === "redirect") res.writeHead(302, { location: "http://127.0.0.1/forbidden" }).end();
  else if (name === "adaptive") res.writeHead(307, { location: "/live.m3u8" }).end();
  else if (name === "play.mp4") res.writeHead(302, { location: "/movie.mp4" }).end();
  else if (name === "slow") setTimeout(() => res.end("{}"), 1000);
  else if (name === "oversize") res.end(" ".repeat(131073));
  else if (name === "malformed") send({ id: "broken", types: 23 });
  else if (name === "caption.vtt")
    res.end("WEBVTT\n\n00:00:00.000 --> 00:00:42.000\nAurora captions\n");
  else if (name === "television") {
    const channel = { name: "News", id: "test:news", type: "tv" };
    if (route === "manifest.json")
      send({
        id: "test.television",
        name: "Channels",
        version: "1.0.0",
        types: ["tv"],
        behaviorHints: { epgProvider: true },
        resources: ["catalog", "stream"],
        catalogs: [
          {
            type: "tv",
            id: "channels",
            extra: [{ name: "skip" }, { name: "limit" }, { name: "date" }],
          },
        ],
      });
    else if (route === "catalog/tv/channels/limit=1000.json") send({ metas: [channel] });
    else if (route === "catalog/tv/channels/limit=40&date=2026-12-23.json")
      send({
        metasDetailed: [
          {
            ...channel,
            videos: [
              {
                id: "airing",
                title: "Morning news",
                startTime: "2026-12-23T00:00:00.000Z",
                endTime: "2026-12-23T01:00:00Z",
              },
            ],
          },
        ],
      });
    else if (route === "stream/tv/test%3Anews.json")
      send({
        streams: [
          { externalUrl: "https://example.invalid/invite" },
          { url: origin + "/live.m3u8" },
          { url: origin + "/live.m3u8" },
          { url: origin + "/alternate.m3u8" },
        ],
      });
    else if (route === "channels.m3u")
      res.end('#EXTM3U\n#EXTINF:-1 group-title="Extra",Sports\n' + origin + "/sport.m3u8\n");
    else res.writeHead(404).end();
  } else if (route === "manifest.json")
    send({
      id: name === "configured" ? "test.cinema" : `test.${name}`,
      name: name === "offline" ? "Unavailable" : "Cinema",
      version: "1.2.0",
      description: "A collection of short films",
      types: ["movie", "series"],
      idPrefixes: ["test:"],
      resources: [
        "catalog",
        "meta",
        { name: "stream", types: ["movie", "series"], idPrefixes: ["test:"] },
        "subtitles",
      ],
      catalogs:
        name === "offline"
          ? []
          : [
              { id: "films", type: "movie", name: "Short films", extra: [{ name: "skip" }] },
              {
                id: "find",
                type: "movie",
                name: "Search",
                extra: [{ name: "search", isRequired: true }, { name: "skip" }],
              },
            ],
    });
  else if (name === "offline") res.writeHead(503).end();
  else if (
    route === "catalog/movie/films.json" ||
    route === "catalog/movie/find/search=light%20%26%20sky.json"
  )
    send({ metas: [null, title, title, { ...title, type: "wrong" }] });
  else if (route === "catalog/movie/films/skip=4.json") send({ metas: [] });
  else if (route === "meta/movie/test%3A7.json")
    send({ meta: { ...title, description: "A winter night.", releaseInfo: "2026" } });
  else if (route === "meta/series/test%3A8.json")
    send({
      meta: {
        id: "test:8",
        type: "series",
        name: "Mountains",
        videos: [{ title: "Summit", season: 2, episode: 1, id: "test:8:2:1" }],
      },
    });
  else if (
    route === "stream/movie/test%3A7.json" ||
    route === "stream/series/test%3A8%3A2%3A1.json"
  )
    send({
      streams: [
        { name: "Insecure", url: "http://unexpected.invalid" },
        { name: "Unsafe", url: "file:///untrusted" },
        {
          name: "HD",
          url: route.startsWith("stream/movie/")
            ? `${origin}/addon/play.mp4`
            : `${origin}/movie.mp4`,
        },
        ...(adaptive ? [{ name: "Adaptive", url: `${origin}/addon/adaptive` }] : []),
      ],
    });
  else if (route === "subtitles/movie/test%3A7.json")
    send({
      subtitles: [
        { id: "eng1", lang: "eng", label: "English", url: `${origin}/addon/caption.vtt` },
      ],
    });
  else res.writeHead(404).end();
  return true;
}
