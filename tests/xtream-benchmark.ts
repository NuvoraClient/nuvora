import type { IncomingMessage, ServerResponse } from "node:http";
import { pipeline } from "node:stream";

// Yield bounded chunks. A first-page read or a cancellation closes the pipeline early.
function* catalog(action: string, channels: number, version: string) {
  const episodes = action === "get_series_info";
  const count = channels * (episodes ? 20 : action === "get_vod_streams" ? 5 : 1);
  yield episodes ? '{"episodes":{' : "[";
  for (let start = 0; start < count; start += 1000) {
    let chunk = start ? "," : "";
    if (episodes) chunk += `"${start / 1000 + 1}":[`;
    for (let i = start; i < start + 1000; i++) {
      const id = i + 1;
      if (i !== start) chunk += ",";
      switch (action) {
        case "get_series_info":
          chunk += `{"id":${id},"episode_num":${id - start},"container_extension":"mp4"}`;
          break;
        case "get_series":
          chunk += `{"series_id":${id},"name":"Series ${id}"}`;
          break;
        case "get_vod_streams":
          chunk += `{"stream_id":${id},"name":"Movie ${id}","container_extension":"mp4"}`;
          break;
        default:
          chunk += `{"stream_id":${id},"name":"${id === 1 ? version : "Channel"} ${id}"}`;
      }
    }
    yield episodes ? `${chunk}]` : chunk;
  }
  yield episodes ? "}}" : "]";
}

export function catalogFixture(req: IncomingMessage, res: ServerResponse, channels: number) {
  if (!req.url?.startsWith("/player_api.php?")) return false;
  const query = new URL(req.url, "https://localhost").searchParams;
  const action = query.get("action");
  if (!action) return false;
  if (req.headers.cookie || req.headers["x-nuvora"] || req.headers.authorization) {
    res.writeHead(403).end();
    return true;
  }
  res.setHeader("Content-Type", "application/json");
  const version = query.get("category_id") === "2" ? "Updated" : "Channel";
  pipeline(catalog(action, channels, version), res, (error) => {
    if (error && !res.destroyed) res.destroy(error);
  });
  return true;
}
