import assert from "node:assert/strict";
import type { IncomingMessage, ServerResponse } from "node:http";

// Return false for the TV harness to serve generated video after authorization.
export function mediaServerFixture() {
  const positions = new Map<string, number>();
  const revoked = new Set<string>();
  let pinChecks = 0;
  return (req: IncomingMessage, res: ServerResponse) => {
    const url = new URL(req.url ?? "/", "https://fixture.invalid");
    const path = url.pathname;
    if (path.startsWith("/api/v2/")) {
      assert.ok(!req.headers.cookie && !req.headers["x-nuvora"]);
      assert.ok(req.headers["x-plex-client-identifier"]);
      const token = req.headers["x-plex-token"];
      if (path === "/api/v2/pins") {
        assert.equal(req.method, "POST");
        assert.ok(!token);
        pinChecks = 0;
        res.end(JSON.stringify({ id: 42, code: "LINK" }));
      } else if (path === "/api/v2/pins/42") {
        assert.ok(!token);
        res.end(JSON.stringify({ authToken: pinChecks++ ? "cloud-token" : null }));
      } else if (path === "/api/v2/resources" && token === "cloud-token") {
        res.end(
          JSON.stringify([
            {
              name: "Server",
              provides: "server",
              accessToken: "PLEX-test",
              connections: [{ uri: `https://${req.headers.host}` }],
            },
          ]),
        );
      } else res.writeHead(401).end();
      return true;
    }
    if (path === "/fixture/media-reset") {
      revoked.clear();
      positions.clear();
      res.writeHead(204).end();
      return true;
    }
    if (path.startsWith("/fixture/revoke-media/")) {
      revoked.add(path.split("/").at(-1) ?? "");
      res.writeHead(204).end();
      return true;
    }
    if (
      !/^\/(emby\/|Users\/AuthenticateByName|UserViews|Items|Videos\/|Sessions\/Playing|library\/|:\/timeline|video\/:\/|protected\/)/.test(
        path,
      )
    )
      return false;
    assert.ok(!req.headers["x-nuvora"] && !req.headers.cookie);
    const emby = path.startsWith("/emby/");
    const plex = /^\/(library|:|video)\//.test(path);
    const system = plex ? "PLEX" : emby ? "EMBY" : "JELLYFIN";
    const token = `${system}-test`;
    const key = path.replace(/^\/emby/, "");
    const send = (payload: unknown) =>
      res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(payload));
    const q = url.searchParams;
    let body = "";
    req.on("data", (chunk) => {
      body += chunk;
    });
    if (key === "/Users/AuthenticateByName") {
      req.on("end", () => {
        const { Username, Pw } = JSON.parse(body);
        if (Username !== "viewer" || Pw !== "test") res.writeHead(401).end();
        else send({ User: { Id: "user" }, AccessToken: token });
      });
      return true;
    }
    const valid = plex
      ? req.headers["x-plex-token"] === token
      : emby
        ? req.headers["x-emby-token"] === token
        : req.headers.authorization?.includes(`Token="${token}"`);
    if (!valid || revoked.has(system)) {
      res.writeHead(403).end();
      return true;
    }
    const ms = positions.get(system) ?? 0;
    const film = plex
      ? {
          type: "movie",
          ratingKey: "7",
          title: "Test film",
          Guid: [{ id: "imdb://tt1234567" }],
          librarySectionID: 3,
          duration: 45000,
          viewOffset: ms,
          Media: [
            { id: "version", height: 720, Part: [{ key: "/library/parts/7/movie.mp4" }] },
            {
              id: "alternative",
              height: 1080,
              bitrate: 3000,
              Part: [
                {
                  key: "/library/parts/8/movie.mp4",
                  Stream: [
                    { streamType: 1, codec: "hevc", height: 1080 },
                    { streamType: 2, codec: "eac3", channels: 6, languageCode: "eng" },
                    { streamType: 3, languageCode: "eng" },
                  ],
                },
              ],
            },
          ],
        }
      : {
          Type: "Movie",
          Id: "7",
          Name: "Test film",
          ProviderIds: { Imdb: "tt1234567" },
          MediaSources: [
            { Id: "version", MediaStreams: [{ Type: "Video", Height: 720 }] },
            {
              Id: "alternative",
              Bitrate: 3000000,
              MediaStreams: [
                { Type: "Video", Height: 1080, Codec: "hevc" },
                { Type: "Audio", Codec: "eac3", Channels: 6, Language: "eng" },
                { Type: "Subtitle", Language: "eng" },
              ],
            },
          ],
          RunTimeTicks: 450000000,
          UserData: { PlaybackPositionTicks: ms * 10000 },
        };
    const base = emby ? "/emby" : "";
    if (key === "/library/sections")
      send({ MediaContainer: { Directory: [{ type: "movie", key: "3", title: "Cinema" }] } });
    else if (key === "/library/sections/3/all" || key === "/library/metadata/7")
      send({ MediaContainer: { Metadata: [film], totalSize: 1 } });
    else if (key === (emby ? "/Users/user/Views" : "/UserViews"))
      send({ Items: [{ Id: "3", Name: "Cinema" }] });
    else if (key === (emby ? "/Users/user/Items" : "/Items") && q.get("ParentId") === "3")
      send({ Items: [film], TotalRecordCount: 1 });
    else if (key === (emby ? "/Users/user/Items/7" : "/Items/7")) send(film);
    else if (key === "/Items/7/PlaybackInfo") {
      req.on("end", () => {
        const settings = JSON.parse(body);
        assert.equal(settings.UserId, "user");
        assert.ok(settings.DeviceProfile.TranscodingProfiles.length);
        send({
          PlaySessionId: "test-session",
          MediaSources: [
            {
              Id: settings.MediaSourceId === "alternative" ? "alternative" : "version",
              SupportsDirectPlay: settings.EnableDirectPlay,
              SupportsTranscoding: settings.EnableTranscoding,
              TranscodingUrl: `${base}/Videos/7/master.m3u8?api_key=remove`,
            },
          ],
        });
      });
    } else if (key === "/video/:/transcode/universal/decision") {
      assert.equal(q.get("directPlay"), "0");
      send({ MediaContainer: { generalDecisionCode: 1001 } });
    } else if (key === "/:/timeline") {
      assert.equal(q.get("ratingKey"), "7");
      positions.set(system, Number(q.get("time")));
      res.writeHead(200).end();
    } else if (key.startsWith("/Sessions/Playing")) {
      req.on("end", () => {
        const report = JSON.parse(body);
        assert.equal(report.ItemId, "7");
        assert.equal(report.PlaySessionId, "test-session");
        positions.set(system, report.PositionTicks / 10000);
        res.writeHead(204).end();
      });
    } else if (key === "/Videos/ActiveEncodings" || key === "/video/:/transcode/universal/stop")
      res.writeHead(204).end();
    else if (key === "/Videos/7/stream" || key === "/library/parts/7/movie.mp4") {
      req.url = "/movie.mp4";
      return false;
    } else if (
      key === "/Videos/7/master.m3u8" ||
      key === "/video/:/transcode/universal/start.m3u8"
    ) {
      if (plex) assert.equal(q.get("directStream"), "0");
      assert.ok(!q.has("api_key"));
      const folder = plex ? "/library/parts/7/" : `${base}/Videos/7/`;
      const segments = Array.from(
        { length: 20 },
        (_, i) => `#EXTINF:2,\n${folder}live${i}.ts\n`,
      ).join("");
      res
        .writeHead(200, { "content-type": "application/vnd.apple.mpegurl" })
        .end(`#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n${segments}#EXT-X-ENDLIST\n`);
    } else if (/^\/(Videos|library\/parts)\/7\/live\d+\.ts$/.test(key)) {
      req.url = `/${key.split("/").at(-1)}`;
      return false;
    } else res.writeHead(404).end();
    return true;
  };
}
