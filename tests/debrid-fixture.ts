import assert from "node:assert/strict";
import type { IncomingMessage, ServerResponse } from "node:http";

// Synthetic provider contracts. The media path is served by the TV harness.
export function debridFixture(req: IncomingMessage, res: ServerResponse) {
  const origin = `https://${req.headers.host}`;
  const { pathname, searchParams } = new URL(req.url ?? "/", origin);
  const movie = `${origin}/movie.mp4`;
  if (!/^\/(oauth\/v2|rest\/1\.0|v4(?:\.1)?|api\/(?:account|folder|item)|v1\/api)\//.test(pathname))
    return false;
  assert.ok(!req.headers.cookie && !req.headers["x-nuvora"]);
  const key = req.headers.authorization?.replace(/^Bearer /, "");
  const send = (data: unknown) =>
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(data));
  const all = (data: unknown) => send({ status: "success", data });
  const tor = (data: unknown) => send({ success: true, data });
  const post = (consume: (params: URLSearchParams) => void) => {
    assert.equal(req.method, "POST");
    assert.equal(req.headers["content-type"], "application/x-www-form-urlencoded");
    let text = "";
    req.on("data", (chunk) => {
      text += chunk;
    });
    req.on("end", () => consume(new URLSearchParams(text)));
  };
  const date = "2030-01-01T00:00:00.000Z";
  const until = 1893456000;
  if (key === "expired") res.writeHead(401).end();
  else if (key === "limited") res.writeHead(429, { "retry-after": "10" }).end();
  else if (key === "redirect") res.writeHead(302, { location: movie }).end();
  else if (pathname.startsWith("/oauth/v2/")) {
    assert.equal(key, undefined);
    if (pathname.endsWith("/code")) {
      assert.equal(searchParams.get("new_credentials"), "yes");
      send({
        user_code: "NUVORA",
        device_code: "device",
        verification_url: "https://real-debrid.com/device",
        expires_in: 1800,
        interval: 5,
      });
    } else if (pathname.endsWith("/credentials")) {
      assert.equal(searchParams.get("code"), "device");
      send({ client_id: "sample", client_secret: "private" });
    } else
      post((body) => {
        assert.equal(body.get("client_id"), "sample");
        assert.equal(body.get("client_secret"), "private");
        assert.equal(body.get("grant_type"), "http://oauth.net/grant_type/device/1.0");
        const code = body.get("code");
        assert.ok(code === "device" || code === "refresh");
        send({
          access_token: code === "device" ? "initial" : "rotated",
          refresh_token: "refresh",
          expires_in: code === "device" ? 1 : 3600,
        });
      });
  } else if (pathname.startsWith("/rest/")) {
    const row = { id: "RD1", filename: "Aurora", status: "downloaded" };
    if (pathname.endsWith("/user")) {
      assert.ok(key === "initial" || key === "rotated");
      send({ id: 42, username: "Comet", type: "premium", expiration: date });
    } else {
      assert.equal(key, "rotated");
      if (pathname.endsWith("/torrents")) send([row]);
      else if (pathname.endsWith("/info/RD1"))
        send({
          ...row,
          files: [
            { id: 1, path: "/other", selected: 0 },
            { id: 2, path: "/Aurora.mp4", selected: 1, bytes: 12000 },
          ],
          links: ["https://example.invalid/a+b&c"],
        });
      else if (pathname.endsWith("/unrestrict/link"))
        post((body) => {
          assert.equal(body.get("link"), "https://example.invalid/a+b&c");
          send({ download: movie });
        });
      else res.writeHead(404).end();
    }
  } else if (pathname.startsWith("/v4")) {
    if (key === "bad") send({ status: "error", error: { code: "AUTH_BAD_APIKEY" } });
    else if (pathname.endsWith("/user"))
      all({
        user: {
          username: key === "missing" ? "Missing" : "Comet",
          isPremium: true,
          isTrial: false,
          premiumUntil: String(until),
        },
      });
    else if (key === "missing") res.writeHead(404).end();
    else if (pathname.endsWith("/status"))
      post((body) => {
        assert.equal(body.get("status"), "ready");
        all({ magnets: [{ id: 12, filename: "Aurora", statusCode: 4 }] });
      });
    else if (pathname.endsWith("/files"))
      post((body) => {
        assert.equal(body.get("id[]"), "12");
        all({
          magnets: [
            {
              id: "12",
              files: [
                {
                  n: "North",
                  e: [{ n: "Aurora.mp4", s: 12000, l: "https://example.invalid/f/1" }],
                },
              ],
            },
          ],
        });
      });
    else if (pathname.endsWith("/unlock"))
      post((body) => {
        assert.equal(body.get("link"), "https://example.invalid/f/1");
        all({ link: movie });
      });
    else res.writeHead(404).end();
  } else if (pathname.startsWith("/api/")) {
    if (key === "busy") send({ status: "error", code: "rate_limit_reached" });
    else if (key === "bad") send({ status: "error", code: "authentication_failed" });
    else if (pathname.endsWith("/info"))
      send({ status: "success", customer_id: "42", premium_until: until });
    else if (pathname.endsWith("/list"))
      send({
        status: "success",
        content:
          searchParams.get("id") === "north"
            ? [{ id: "film", name: "Aurora.mp4", size: 12000, type: "file" }]
            : [{ id: "north", name: "Aurora", type: "folder" }],
      });
    else if (pathname.endsWith("/details") && searchParams.get("id") === "film")
      send({
        status: "success",
        id: "film",
        name: "Aurora.mp4",
        size: 12000,
        link: key === "unsafe" ? "http://example.invalid" : movie,
      });
    else res.writeHead(404).end();
  } else if (pathname.endsWith("/user/me")) tor({ id: 42, plan: 3, premium_expires_at: date });
  else if (pathname.endsWith("/downloads/mylist"))
    tor([
      {
        id: 17,
        name: "Aurora",
        download_type: key === "usenet" || key === "webdl" ? key : "torrent",
        cached: true,
      },
    ]);
  else if (
    pathname === `/v1/api/${key === "webdl" || key === "usenet" ? key : "torrents"}/myitem` &&
    searchParams.get("id") === "17"
  )
    tor({
      id: 17,
      download_present: true,
      files: [
        { id: 1, name: "Not safe", infected: true },
        { id: 0, name: "Aurora.mp4", size: 12000 },
      ],
    });
  else if (pathname.endsWith("/requestdl")) {
    assert.equal(key, undefined);
    const token = searchParams.get("token");
    const route = token === "webdl" || token === "usenet" ? token : "torrents";
    if (route === "torrents") assert.equal(token, "fixture+key");
    assert.equal(pathname, `/v1/api/${route}/requestdl`);
    const field = route === "webdl" ? "web_id" : route === "usenet" ? "usenet_id" : "torrent_id";
    assert.equal(searchParams.get(field), "17");
    assert.equal(searchParams.get("file_id"), "0");
    assert.equal(searchParams.get("redirect"), "false");
    tor(movie);
  } else res.writeHead(404).end();
  return true;
}
