import type { MediaKind } from "../../core/media.ts";

export function classify(path: string, radio = false, duration = 0): MediaKind {
  if (radio) return "radio";
  // Later segments can contain credentials that look like another media type.
  const route = /\/(series|live|movie)\//i.exec(path)?.[1]?.toLowerCase();
  if (route === "series") return "episode";
  if (route === "live") return "live";
  if (route === "movie" || duration > 0 || /\.(mp4|mkv|webm|mov|avi)$/i.test(path)) return "vod";
  return "live";
}

export interface CatalogTitle {
  id: string;
  type: string;
  name: string;
}
export function identity(provider: string, title: CatalogTitle) {
  // Only globally scoped IDs may collapse records across different providers.
  const scope = /^tt[0-9]{7,}$/.test(title.id) ? "imdb" : `provider:${provider}`;
  return JSON.stringify([scope, title.type, title.id]);
}
