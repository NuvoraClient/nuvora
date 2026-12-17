import type { IncomingMessage, ServerResponse } from "node:http";

// Only served on ephemeral loopback TLS listeners. No third-party requests.
export function xtreamFixture(req: IncomingMessage, res: ServerResponse) {
  if (!req.url?.startsWith("/player_api.php?")) return false;
  const query = new URL(req.url, "https://localhost").searchParams;
  const send = (data: unknown) => {
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify(data));
    return true;
  };
  if (req.headers.cookie || req.headers["x-nuvora"] || req.headers.authorization) {
    res.writeHead(403).end();
    return true;
  }
  const user = query.get("username");
  if (query.get("password") !== "sample+pass&key" || user !== "test user")
    return send({
      user_info: user === "expired" ? { auth: "1", status: "Active", exp_date: "1" } : { auth: 0 },
    });
  const category = query.get("category_id");
  switch (query.get("action")) {
    case null:
      return send({
        user_info: {
          auth: 1,
          status: "Active",
          exp_date: null,
          allowed_output_formats: ["ts", "m3u8"],
        },
        server_info: { url: "untrusted.invalid", timezone: "UTC" },
      });
    case "get_live_categories":
      return send([{ category_id: 5, category_name: "Local news" }]);
    case "get_vod_categories":
      return send(
        Array.from({ length: 51 }, (_, i) => ({
          category_id: String(i + 1),
          category_name: i ? `Films ${i}` : "Cinema",
        })),
      );
    case "get_series_categories":
      return send([{ category_id: "6", category_name: "Drama" }]);
    case "get_live_streams":
      return send(
        category === "5"
          ? [
              {
                category_id: 5,
                name: "Channel 1",
                epg_channel_id: "channel.test",
                stream_icon: "https://icons.invalid/news.png",
                stream_id: 20,
                tv_archive: 1,
                tv_archive_duration: "3",
              },
            ]
          : [],
      );
    case "get_vod_streams":
      if (category === "2")
        return send([
          { stream_id: "1", name: "Incomplete", container_extension: "mp4" },
          { stream_id: "2", name: "Invalid", container_extension: "../file" },
        ]);
      return send(
        category === "1"
          ? [
              {
                name: "Demo film",
                stream_id: "42",
                category_id: 1,
                container_extension: "mp4",
                direct_source: "https://untrusted.invalid/",
              },
              { category_id: 7, name: "Other", stream_id: 94 },
            ]
          : [],
      );
    case "get_series":
      return send(
        category === "6" ? [{ series_id: 18, name: "On the coast", category_id: 6 }] : [],
      );
    case "get_series_info":
      return send(
        query.get("series_id") === "18"
          ? {
              episodes: {
                "10": [{ id: 80, episode_num: 4, container_extension: "mp4", title: "Later" }],
                "2": [
                  {
                    id: "71",
                    episode_num: 3,
                    title: "Arrival",
                    container_extension: "mp4",
                    info: { duration_secs: "58" },
                  },
                ],
              },
            }
          : {},
      );
    default:
      res.writeHead(404).end();
      return true;
  }
}
