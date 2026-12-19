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
          max_connections: "2",
          allowed_output_formats: ["ts", "m3u8", "mpd"],
        },
        server_info: { url: "untrusted.invalid", timezone: "UTC" },
      });
    case "get_live_categories":
      return send([
        { category_id: 5, category_name: "Local news" },
        { category_id: "8", category_name: "Music" },
      ]);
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
      if (category === "8" || !category)
        return send([
          {
            category_id: "8",
            stream_type: "radio_streams",
            name: "Night FM",
            stream_id: 81,
            tv_archive: 1,
            tv_archive_duration: 3,
            direct_source: "https://untrusted.invalid/radio",
          },
          { category_id: 8, stream_type: "live", is_radio: false, name: "Radio TV", stream_id: 82 },
          { category_id: 8, is_radio: true, name: "Day FM", stream_id: 83 },
          { category_id: 99, radio: "1", name: "Wrong group", stream_id: 84 },
        ]);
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
      if (!category)
        return send([
          {
            name: "Westward",
            year: 2019,
            stream_id: "443",
            category_id: 1,
            container_extension: "mp4",
            stream_icon: "https://images.invalid/westward.png",
          },
        ]);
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
      if (!category)
        return send([
          {
            series_id: 18,
            name: "On the coast",
            year: 2021,
            category_id: 6,
            cover: "https://images.invalid/coast.jpg",
          },
        ]);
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
