import { z } from "zod";
export const kinds = [
  "m3u",
  "xtream",
  "jellyfin",
  "emby",
  "plex",
  "webdav",
  "addon",
  "debrid",
  "metadata",
] as const;
export const routing = ["direct", "api", "full"] as const;
const url = z.string().max(8192).url();
export const endpoint = z.strictObject({
  url,
  guide: url.optional(),
  username: z.string().max(512).optional(),
  password: z.string().max(2048).optional(),
  key: z.string().max(4096).optional(),
});
export const connection = z.strictObject({
  label: z
    .string()
    .trim()
    .min(1)
    .max(64)
    .regex(/^[^\n\r:/]+$/),
  kind: z.enum(kinds),
  endpoint: endpoint.optional(),
  mode: z.enum(routing).default("full"),
  lan: z.boolean().default(false),
  expose: z.boolean().default(false),
  capacity: z.int().min(1).max(999).nullable().default(null),
  profiles: z.array(z.int().positive()).max(100).default([]),
  hours: z.int().min(0).max(24).default(24),
  guideHours: z.int().min(0).max(24).default(24),
  revision: z.int().positive().optional(),
});
export type Connection = z.infer<typeof connection> & {
  id: number;
  revision: number;
  owner: number | null;
  refreshed: string | null;
  guided: string | null;
  lastError: string | null;
};
