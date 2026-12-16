import type { MediaKind } from "../../core/media.ts";

export function classify(path: string, radio = false, duration = 0): MediaKind {
  if (radio) return "radio";
  if (/\/series\//i.test(path)) return "episode";
  if (/\/live\//i.test(path)) return "live";
  if (duration > 0 || /\/movie\/|\.(mp4|mkv|webm|mov|avi)$/i.test(path)) return "vod";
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
