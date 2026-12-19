import type { IncomingMessage, ServerResponse } from "node:http";

// Synthetic portal on the existing loopback HTTPS fixture. Each handshake
// invalidates the previous bearer. A playback link is signed for one session.
let serial = 0;
const mac = "02:00:00:00:01:02";
const command = "opaque + key&channel=77";
export function portalFixture(req: IncomingMessage, res: ServerResponse, managed = false) {
  if (!req.url?.startsWith("/fixture/portal.php?")) return false;
  const query = new URL(req.url, "https://localhost").searchParams;
  const send = (js: unknown) => {
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify({ js }));
    return true;
  };
  if (
    req.headers["x-nuvora"] ||
    !req.headers.cookie?.match(/^mac=02:00:00:00:01:0[2-6]$/) ||
    req.headers["user-agent"] !== (managed ? "Nuvora/1" : "Nuvora Android/0.1")
  ) {
    res.writeHead(403).end();
    return true;
  }
  const action = `${query.get("type")}/${query.get("action")}`;
  if (action === "stb/handshake" && !req.headers.authorization)
    return send({ token: `synthetic-${++serial}` });
  if (!serial || req.headers.authorization !== `Bearer synthetic-${serial}`) {
    res.writeHead(401).end();
    return true;
  }
  const registration = req.headers.cookie.slice(4);
  switch (action) {
    case "stb/get_profile":
      return send({
        id: 1,
        mac: registration.endsWith("03") ? mac : registration,
        status: registration.endsWith("04") ? 1 : 0,
        end_date: registration.endsWith("05") ? 1 : 0,
      });
    case "itv/get_genres":
      return send([
        { id: "*", title: "All" },
        { id: 1, title: "News" },
        { id: 2, title: "Restricted", censored: 1 },
        { id: 3, title: "Invalid link" },
      ]);
    case "itv/get_all_channels":
      return send({
        total_items: registration.endsWith("06") ? 4 : 3,
        data: [
          {
            id: "77",
            name: "Portal News",
            logo: "https://icons.invalid/portal.png",
            tv_genre_id: 1,
            cmd: command,
            xmltv_id: "demo",
          },
          { id: "78", name: "Locked", tv_genre_id: 1, cmd: "locked", locked: "1" },
          { id: "79", name: "Bad link", tv_genre_id: 3, cmd: "invalid" },
        ],
      });
    case "itv/create_link":
      if (query.get("cmd") === "invalid")
        return send({ cmd: "ffmpeg http://insecure.invalid/watch" });
      if (query.get("cmd") !== command) return send({ error: "unavailable" });
      return send({
        cmd: `ffmpeg ${managed ? "http" : "https"}://${req.headers.host}/live.m3u8?lease=${serial}`,
      });
    default:
      return send(null);
  }
}
