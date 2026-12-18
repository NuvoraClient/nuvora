import assert from "node:assert/strict";
import type { IncomingMessage, ServerResponse } from "node:http";
import { createRequire } from "node:module";

// Opt-in interoperability check. Install the official SDK outside the workspace.
// Run only our synthetic handler code, never code from a remote addon.
export function sdkFixture() {
  const { addonBuilder, getRouter } = createRequire(import.meta.url)("stremio-addon-sdk");
  const builder = new addonBuilder({
    id: "dev.nuvora.sdk",
    name: "Nuvora SDK test",
    version: "1.0.0",
    description: "A synthetic test catalog",
    types: ["movie"],
    resources: ["meta", "stream", "subtitles"],
    idPrefixes: ["test:"],
    catalogs: [
      {
        id: "movies",
        name: "Films",
        type: "movie",
        extra: [{ name: "search", isRequired: true }, { name: "skip" }],
      },
    ],
  });
  const video = { id: "test:7", type: "movie", name: "Aurora" };
  type Request = { id: string; extra: Record<string, string> };
  builder.defineCatalogHandler(async ({ extra }: Request) => ({
    metas: extra.search === "light & sky" && extra.skip === "20" ? [video] : [],
  }));
  builder.defineMetaHandler(async ({ id }: Request) => ({
    meta: { ...video, id, description: "SDK response" },
  }));
  builder.defineStreamHandler(async ({ id }: Request) => ({
    streams: id === video.id ? [{ url: "https://cdn.invalid/movie.mp4" }] : [],
  }));
  builder.defineSubtitlesHandler(async ({ id }: Request) => ({
    subtitles:
      id === video.id ? [{ id: "eng", lang: "eng", url: "https://cdn.invalid/caption.vtt" }] : [],
  }));
  const route = getRouter(builder.getInterface());
  return (req: IncomingMessage, res: ServerResponse) => {
    if (!req.url?.startsWith("/sdk/")) return false;
    assert.ok(!req.headers.cookie && !req.headers["x-nuvora"]);
    req.url = req.url.slice(4);
    route(req, res, () => res.writeHead(404).end());
    return true;
  };
}
