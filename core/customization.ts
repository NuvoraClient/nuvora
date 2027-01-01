import { z } from "zod";

const label = z
  .string()
  .trim()
  .min(1)
  .max(80)
  .refine((v) => !v.includes("://") && !v.includes("\0"));
const color = z.string().regex(/^#[0-9a-fA-F]{6}$/);
const flag = z.boolean();
const size = z.enum(["Small", "Normal", "Large"]);
const reference = z.string().regex(/^[a-f0-9]{64}$/);
const guideScope = z.strictObject({
  playlist: z.int().positive().optional(),
  group: z
    .string()
    .max(512)
    .refine((v) => !v.includes("://") && !v.includes("\0"))
    .optional(),
  favorites: flag.optional(),
});
export const source = z.enum([
  "list",
  "movies",
  "series",
  "newMovies",
  "newSeries",
  "trendingMovies",
  "trendingSeries",
  "next",
  "recommended",
  "history",
  "favorites",
  "liveHistory",
  "liveFavorites",
  "now",
  "upcoming",
  "collection",
  "addon",
  "server",
  "vod",
  "shows",
  "added",
]);
const shelf = z.strictObject({
  id: z.string().regex(/^[a-zA-Z0-9-]{1,48}$/),
  title: label,
  source,
  filters: z.record(reference, z.record(z.string().max(80), label)).optional(),
  refs: z.array(reference).max(12).optional(),
  hidden: flag.optional(),
  style: z.enum(["Auto", "Poster", "Landscape", "Compact"]).optional(),
  size: size.optional(),
  count: z.int().min(1).max(12).optional(),
  sort: z.enum(["Provider", "Title", "Newest", "Oldest"]).optional(),
  filter: z
    .string()
    .max(80)
    .refine((v) => !v.includes("://") && !v.includes("\0"))
    .optional(),
  genre: label.optional(),
  year: z.int().min(1880).max(2100).optional(),
});
export const appearance = {
  accent: color,
  canvas: color,
  panel: color,
  ink: color,
  focusColor: color,
  font: z.enum(["Default", "sans-serif-medium", "sans-serif-condensed", "serif", "monospace"]),
  fontScale: z.literal([90, 100, 110, 125]),
  uiScale: z.literal([90, 100, 110, 120]),
  radius: z.literal([0, 6, 12, 20]),
  spacing: size,
  motion: z.literal([0, 50, 100, 150]),
  dim: z.literal([0, 25, 50, 75, 90]),
  blur: z.literal([0, 8, 16, 32]),
  opacity: z.literal([60, 75, 90, 100]),
  posterSize: size,
  aspect: z.enum(["Poster", "Landscape", "Square"]),
  density: size,
  logos: flag,
  ratings: flag,
  quality: flag,
  watched: flag,
  progressBars: flag,
};
const theme = z.strictObject({ name: label, values: z.strictObject(appearance).partial() });
export const destination = z.enum([
  "home",
  "movies",
  "series",
  "live",
  "search",
  "list",
  "favorites",
  "recordings",
]);
const unique = (items: { id: string }[]) => new Set(items.map((i) => i.id)).size === items.length;
const categories = {
  Appearance: { ...appearance, customThemes: z.array(theme).max(12) },
  Home: {
    hero: flag,
    heroRow: z.string().regex(/^[a-zA-Z0-9-]{1,48}$/),
    continueRow: flag,
    shelves: z.array(shelf).max(40).refine(unique),
  },
  Navigation: {
    navigation: z
      .array(
        z.strictObject({
          id: z.string().regex(/^[a-zA-Z0-9-]{1,48}$/),
          page: z.union([destination, z.enum(["group", "addon"])]),
          ref: reference.optional(),
          scope: guideScope.optional(),
          title: label,
          hidden: flag.optional(),
        }),
      )
      .min(1)
      .max(24)
      .refine(unique)
      .refine((items) => items.some((i) => i.page === "home" && !i.hidden)),
    startup: destination,
    side: z.enum(["Left", "Right"]),
    expand: flag,
  },
  Guide: {
    guideLayout: z.enum(["Standard", "Compact", "Spacious"]),
    rowHeight: z.literal([0, 42, 50, 60, 72]),
    timeline: z.literal([0, 30, 60, 90, 120, 180]),
    channelLogos: flag,
    logoSize: size,
    channelNumbers: flag,
    channelNames: flag,
    programmeColor: color,
    selectedColor: color,
    nowColor: color,
    guideOpacity: z.literal([60, 75, 90, 100]),
    guideInfo: z.enum(["Off", "Brief", "Full"]),
    previewArt: flag,
    liveStart: z.enum(["Guide", "Last channel", "Selected channel"]),
    startGroup: guideScope,
    startChannel: guideScope.extend({ channel: z.int().positive(), identity: reference }),
    lastAction: z.enum(["Previous", "History"]),
    reverse: flag,
    wrap: flag,
  },
};
export const customization = {
  ...categories.Appearance,
  ...categories.Home,
  ...categories.Navigation,
  ...categories.Guide,
};
export const sections: Record<string, string[]> = {
  ...Object.fromEntries(Object.entries(categories).map(([k, v]) => [k, Object.keys(v)])),
  General: ["clockFormat", "language", "small", "rows", "tabs"],
  Theme: ["theme"],
  Sources: [
    "metadataProvider",
    "sourceOrder",
    "sourceMode",
    "sourceQuality",
    "sourceMaxHeight",
    "sourceHdr",
    "sourceCodec",
    "sourceAudio",
    "sourceMaxGB",
    "sourceWait",
    "sourceReleaseOrder",
    "sourceIncludeRemux",
  ],
  "Playback segments": ["skipRecap", "skipIntro", "skipCredits", "skipPreview"],
  System: ["performance"],
  Recording: ["recordingQuality", "recordingBuffer", "recordingQuota"],
  Controls: ["remote", "channelFormats", "backupChannels"],
  Output: [
    "matchDisplay",
    "decoder",
    "passthrough",
    "audioDelay",
    "subtitleDelay",
    "ratio",
    "crop",
    "zoom",
  ],
  Playback: [
    "audio",
    "subtitles",
    "subtitleTypeOrder",
    "autoplay",
    "forward",
    "rewind",
    "buffer",
    "size",
    "style",
  ],
};
export const configurable = Object.values(sections).flat();
