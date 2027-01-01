import { z } from "zod";
import { configurable, customization } from "./customization.ts";
import { scheduleRule } from "./schedule.ts";
import { themes } from "./settings.ts";

export const syncVersion = 8;
export const releaseTypes = [
  "Remux",
  "Blu-ray",
  "WEB-DL",
  "WEBRip",
  "HDTV",
  "DVD",
  "Other",
  "Unknown",
];
export const subtitleTypes = ["Normal", "SDH", "Forced"];

const language = z.string().regex(/^(?:[a-z]{2,3})?$/);
const order = (ids: string[]) =>
  z
    .array(z.enum(ids))
    .length(ids.length)
    .refine((rows) => new Set(rows).size === ids.length);
const interval = z.literal([5, 10, 15, 20, 30, 60]);
const resolution = z.literal([0, 2160, 1080, 720, 480]);
const skipMode = z.enum(["BUTTON", "AUTO", "OFF"]);
// IDs are hints for ranking existing sources. Never accept endpoints or provider credentials.
const sourceKey = z
  .string()
  .regex(
    /^(?:PLAYLIST:(?:playlist|connection|direct)-[1-9]\d{0,9}|ADDON:(?:server-[1-9]\d{0,9}|[A-Za-z0-9+/]{43}=)|(?:SERVER|CLOUD|FOLDER):(?:(?:connection|direct)-[1-9]\d{0,9})?)$/,
  );
export const portable = {
  clockFormat: z.enum(["Automatic", "AM/PM", "24-hour"]),
  metadataProvider: z
    .string()
    .regex(
      /^(?:auto|cinemeta|managed:[1-9]\d{0,9}|addon:(?:server-[1-9]\d{0,9}|[A-Za-z0-9+/]{43}=))$/,
    ),
  sourceOrder: z
    .array(sourceKey)
    .max(500)
    .refine((keys) => new Set(keys).size === keys.length),
  sourceReleaseOrder: order(releaseTypes),
  sourceIncludeRemux: z.boolean(),
  subtitleTypeOrder: order(subtitleTypes),
  sourceMode: z.enum(["Provider first", "Best match", "Always ask"]),
  sourceQuality: resolution,
  sourceMaxHeight: resolution,
  sourceHdr: z.enum(["Auto", "SDR", "HDR10", "HDR10+", "Dolby Vision"]),
  sourceCodec: z.enum(["Auto", "HEVC", "H.264", "AV1", "VP9"]),
  sourceAudio: language,
  sourceMaxGB: z.number().min(0).max(1000).multipleOf(0.01),
  sourceWait: z.literal([0, 1, 3, 5, 10, 15]),
  skipRecap: skipMode,
  skipIntro: skipMode,
  skipCredits: skipMode,
  skipPreview: skipMode,
  ...customization,
  performance: z.enum(["Automatic", "Low memory", "Balanced", "High performance"]),
  recordingQuality: z.enum(["Best", "1080p", "720p", "480p"]),
  recordingBuffer: z.literal([64, 256, 512, 1024]),
  recordingQuota: z.literal([512, 2048, 4096, 8192, 16384]),
  small: z.boolean(),
  language: z.string().regex(/^[a-z]{2}(-[A-Z]{2})?$/),
  remote: z.partialRecord(
    z.enum(["Home", "TV guide", "Live player", "Movie or episode"]),
    z.record(z.string().regex(/^[0-9]{1,3}\+?$/), z.string().max(48)),
  ),
  channelFormats: z.record(z.string().regex(/^[1-9]\d{0,9}$/), z.enum(["HLS", "TS", "DASH"])),
  backupChannels: z.record(
    z.string().regex(/^[1-9]\d{0,9}$/),
    z.strictObject({
      id: z.int().positive(),
      playlist: z.int().nonnegative().optional(),
      group: z.string().max(256).optional(),
      favorites: z.boolean().optional(),
    }),
  ),
  audioDelay: z.int().min(-1000).max(1000).multipleOf(50),
  subtitleDelay: z.int().min(-5000).max(5000).multipleOf(100),
  zoom: z.int().min(100).max(200).multipleOf(10),
  crop: z.boolean(),
  ratio: z.enum(["SOURCE", "STANDARD", "WIDE", "CINEMA"]),
  matchDisplay: z.enum(["SEAMLESS", "RATE", "SOURCE", "OFF"]),
  decoder: z.enum(["AUTO", "HARDWARE", "SOFTWARE"]),
  passthrough: z.boolean(),
  theme: z.enum(themes),
  audio: language,
  subtitles: z.union([language, z.enum(["forced", "off"])]),
  size: z.enum(["AUTO", "SMALL", "NORMAL", "LARGE", "LARGER", "LARGEST"]),
  style: z.enum(["AUTO", "OUTLINE", "WHITE_ON_BLACK", "YELLOW_ON_BLACK", "BLACK_ON_WHITE"]),
  rewind: interval,
  forward: interval,
  autoplay: z.literal([0, 5, 10, 15]),
  buffer: z.enum(["AUTO", "QUICK", "STEADY"]),
  rows: order(["list", "movies", "series", "newMovies", "newSeries"]),
  tabs: order(["home", "movies", "series", "live"]),
};
const text = z.string().max(512);
const card = z.strictObject({
  kind: z.enum(["SHOW", "SEASON", "MOVIE", "EPISODE"]),
  match: text,
  title: text,
  year: z.int().optional(),
  season: z.int().optional(),
  number: z.int().optional(),
});
const watch = z
  .strictObject({
    id: text,
    title: text,
    year: z.int().optional(),
    tmdb: z.int().optional(),
    video: text.optional(),
    season: z.int().optional(),
    episode: z.int().optional(),
    name: text.optional(),
    tvdb: z.int().optional(),
    seconds: z.int().nonnegative(),
    duration: z.int().nonnegative(),
    media: z.int().nonnegative(),
    watched: z.boolean(),
  })
  .refine(
    (row) =>
      row.video === undefined ||
      (row.season !== undefined && row.episode !== undefined && row.name !== undefined),
  );
const providers = z
  .array(
    z.strictObject({
      id: z.string().uuid(),
      type: z.enum(["addon", "cloud", "server", "folder", "metadata", "playlist"]),
      label: z.string().max(128),
      enabled: z.boolean(),
      origin: z
        .string()
        .regex(/^https:\/\/[a-zA-Z0-9.-]+(:\d+)?$/)
        .optional(),
    }),
  )
  .max(500);
export function validRecord(name: string, value: unknown) {
  let rule: z.ZodType | undefined;
  if (Object.hasOwn(portable, name)) rule = portable[name as keyof typeof portable];
  if (/^collection:[a-f0-9-]{36}$/.test(name)) rule = z.string().trim().min(1).max(60);
  if (/^pick:(watchlist|[a-f0-9-]{36}):[a-f0-9]{64}$/.test(name)) rule = card;
  if (/^(watch|episode):[a-f0-9]{64}$/.test(name)) rule = watch;
  if (/^dismissed:[a-f0-9]{64}$/.test(name)) rule = z.string().regex(/^[a-f0-9]{64}$/);
  if (/^match:[a-f0-9]{64}$/.test(name))
    rule = z.strictObject({
      id: z.string().regex(/^[A-Za-z0-9+/]{43}=$/),
      episode: z.boolean(),
      value: z.string().max(100),
    });

  if (/^favorite:[1-9][0-9]{0,8}$/.test(name)) rule = z.boolean();
  if (/^progress:[1-9][0-9]{0,8}$/.test(name))
    rule = z.strictObject({
      revision: z.int().nonnegative(),
      seconds: z.number().min(0).max(31536000),
      watched: z.boolean(),
    });
  if (/^refresh:[1-9]\d{0,8}$/.test(name))
    rule = z.strictObject({
      playlist: z.int().min(0).max(24),
      guide: z.int().min(0).max(24),
      schedule: scheduleRule.optional(),
      guideSchedule: scheduleRule.optional(),
    });
  if (name === "providers") rule = providers;
  if (name === "vault") rule = z.string().regex(/^[A-Za-z0-9+/=]{64,262144}$/);
  return !!rule && (value === null || rule.safeParse(value).success);
}
export const push = z
  .strictObject({
    writer: z.uuid().optional(),
    sequence: z.int().positive().max(2147483647).optional(),
    epoch: z.uuid(),
    edits: z
      .array(
        z.strictObject({
          id: z.uuid(),
          name: z.string().max(160),
          base: z.int().min(0),
          value: z.json(),
          seed: z.boolean().optional(),
        }),
      )
      .min(1)
      .max(50),
  })
  .refine(({ writer, sequence, edits }) =>
    writer === undefined
      ? sequence === undefined
      : sequence !== undefined && new Set(edits.map((e) => e.id)).size === edits.length,
  );

export const settingsMap = z
  .record(z.string(), z.json())
  .refine(
    (values) =>
      Object.entries(values).every(
        ([name, value]) =>
          configurable.includes(name) && value !== null && validRecord(name, value),
      ),
    "Invalid customization value",
  );
export const settingsTemplate = z.strictObject({
  name: z.string().trim().min(1).max(48),
  settings: settingsMap,
});
