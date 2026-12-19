import { createCipheriv, createDecipheriv, pbkdf2, randomBytes } from "node:crypto";
import { promisify } from "node:util";
import { z } from "zod";
import { validOrigin } from "../core/addons.ts";
import { themes } from "../core/settings.ts";
import { portable, settingsMap, settingsTemplate, validRecord } from "../core/sync.ts";
import { addonPolicy } from "../packages/api/contracts.ts";
import type { Query } from "../packages/database/index.ts";
import { portalReference } from "../packages/iptv/m3u.ts";
import { Failure } from "./failure.ts";
import { digest, vault } from "./security.ts";

const derive = promisify(pbkdf2);
export async function archiveKey(password: string, salt = randomBytes(16)) {
  return { salt, key: await derive(password, salt, 600000, 32, "sha256") };
}
type Key = Awaited<ReturnType<typeof archiveKey>>;
const header = Buffer.from("Nuvora01");
export function encodeArchive(raw: string, { salt, key }: Key) {
  const nonce = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, nonce);
  cipher.setAAD(header);
  return Buffer.concat([
    header,
    salt,
    nonce,
    cipher.update(raw, "utf8"),
    cipher.final(),
    cipher.getAuthTag(),
  ]).toString("base64");
}

export const sections = z.enum(["settings", "lists", "activity", "providers", "library"]);
export const selection = z.array(sections).min(1).max(5);
export const options = z.strictObject({
  sections: selection,
  secrets: z.boolean(),
  username: z
    .string()
    .regex(/^[A-Za-z0-9._-]{3,48}$/)
    .optional(),
});
export type Selection = z.infer<typeof options>;
const preference = z.enum(themes).nullable();
const record = z
  .strictObject({ name: z.string(), data: z.json() })
  .refine((r) => validRecord(r.name, r.data));
const groupName = z.string().min(1).max(48);
const group = z.strictObject({
  name: groupName,
  preferences: settingsMap.optional(),
  theme: z.enum(themes),
});
const template = z.strictObject({
  name: groupName,
  mode: z.enum(["preference", "lock"]),
  theme: preference,
});
const account = z.strictObject({
  appearance: groupName.nullable().optional(),
  username: z.string().regex(/^[A-Za-z0-9._-]{3,48}$/),
  preferred_theme: preference,
  locked_theme: preference,
  can_import: z.boolean(),
  can_record: z.boolean(),
  device_limit: z.int().nullable(),
  playback_limit: z.int().nullable(),
  records: z.array(record),
  locks: z
    .array(record)
    .refine((rows) => rows.every((r) => Object.hasOwn(portable, r.name) && r.name !== "theme")),
  tables: z.record(
    z.string(),
    z.array(z.record(z.string(), z.union([z.string(), z.boolean(), z.number(), z.null()]))),
  ),
});
const archive = options.extend({
  version: z.literal(1),
  kind: z.literal("server"),
  created: z.string(),
  defaultTheme: z.enum(themes).optional(),
  addons: addonPolicy.optional(),
  groups: z.array(group).optional(),
  templates: z.array(template).optional(),
  preferences: settingsMap.optional(),
  settingsTemplates: z.array(settingsTemplate).optional(),
  accounts: z.array(account).min(1),
});
export type Archive = z.infer<typeof archive>;
type Table = Record<string, string | number | null | boolean>;
const tables = {
  playlists: "id name enabled quick revision handle display_position parts",
  media:
    "id fingerprint address title kind category provider duration visible channel_name channel_number channel_position favorite seconds completed progress_updated live_watched",
  channel_groups: "id name",
  playlist_items:
    "playlist media title kind category provider duration logo archive_days archive_zone series season episode connections recordable usable",
  lineup: "playlist media kind code category",
  lineup_selection: "playlist kind code",
  group_order: "playlist kind category position",
  playlist_shows: "playlist ref title code category poster",
  guide_settings: "playlist media channel minutes",
  hidden_channels: "name media",
  channel_group_members: "group_id media",
  channel_logos: "media revision pixels",
};
const owned = ["playlists", "media", "channel_groups", "hidden_channels"];
function category(name: string) {
  if (name.startsWith("pick:") || name.startsWith("collection:")) return "lists";
  if (name.startsWith("watch:") || name.startsWith("episode:")) return "activity";
  if (
    name === "vault" ||
    name === "providers" ||
    name.startsWith("refresh:") ||
    name.startsWith("match:")
  )
    return "providers";
  return "settings";
}
function allowed(name: string, config: Selection) {
  return config.sections.includes(category(name)) && (name !== "vault" || config.secrets);
}
function validate(data: unknown) {
  const result = archive.parse(data);
  if (
    result.username &&
    (result.preferences ||
      result.settingsTemplates ||
      result.groups ||
      result.templates ||
      result.defaultTheme ||
      result.addons)
  )
    throw Error();
  if (result.addons && !result.addons.rules.every((row) => validOrigin(row.origin))) throw Error();
  const names = new Set<string>();
  for (const member of result.accounts) {
    if (names.has(member.username) || member.records.some((row) => !allowed(row.name, result)))
      throw Error();
    names.add(member.username);
    if (result.username && member.username !== result.username) throw Error();
    if (result.sections.includes("library") && Object.keys(tables).some((t) => !member.tables[t]))
      throw Error();
    if (result.sections.includes("activity") && !member.tables.media) throw Error();
    for (const [table, rows] of Object.entries(member.tables)) {
      if (!Object.hasOwn(tables, table)) throw Error();
      const keys = tables[table as keyof typeof tables].split(" ");
      for (const row of rows) {
        if (
          table === "media" &&
          result.secrets &&
          result.sections.includes("library") &&
          !row.address
        )
          throw Error();
        if (Object.keys(row).some((k) => !keys.includes(k))) throw Error();
        if (!result.secrets && (row.address || row.logo || row.poster)) throw Error();
        if (row.address) {
          const address = String(row.address);
          if (portalReference.test(address)) continue;
          const url = new URL(address.startsWith("{") ? JSON.parse(address).url : address);
          if (url.protocol !== "https:" || url.username || url.password) throw Error();
        }
      }
    }
  }
  return result;
}
export async function decodeArchive(encoded: string, password: string) {
  try {
    const raw = Buffer.from(encoded, "base64");
    if (raw.length < 53 || !raw.subarray(0, 8).equals(header)) throw Error();
    const { key } = await archiveKey(password, raw.subarray(8, 24));
    const decipher = createDecipheriv("aes-256-gcm", key, raw.subarray(24, 36));
    decipher.setAAD(header);
    decipher.setAuthTag(raw.subarray(-16));
    const data = JSON.parse(
      Buffer.concat([decipher.update(raw.subarray(36, -16)), decipher.final()]).toString(),
    );
    return validate(data);
  } catch {
    throw new Failure(400, "Check the passphrase, archive version and file integrity");
  }
}
export async function collect(q: Query, config: Selection, secret: string): Promise<Archive> {
  const addresses = vault(secret);
  const accounts = await q<z.infer<typeof account> & { id?: number }>(
    `SELECT id,username,(SELECT name FROM appearance_groups WHERE id=appearance_group) AS appearance,preferred_theme,locked_theme,can_import,can_record,device_limit,playback_limit FROM accounts WHERE ($1::text IS NULL OR username=$1) ORDER BY id FOR UPDATE`,
    [config.username ?? null],
  );
  if (!accounts.length) throw new Failure(404, "Account not found");
  for (const member of accounts) {
    const owner = member.id;
    delete member.id;
    member.records = (
      await q<z.infer<typeof record>>(
        "SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL ORDER BY revision",
        [owner],
      )
    ).filter((row) => allowed(row.name, config));
    member.locks = config.sections.includes("settings")
      ? await q("SELECT name,data FROM sync_policy WHERE owner=$1", [owner])
      : [];
    member.tables = {};
    for (const [table, fields] of Object.entries(tables)) {
      if (
        !config.sections.includes("library") &&
        !(table === "media" && config.sections.includes("activity"))
      )
        continue;
      const filter = owned.includes(table)
        ? "owner=$1"
        : table === "channel_group_members"
          ? "group_id IN (SELECT id FROM channel_groups WHERE owner=$1)"
          : table === "channel_logos"
            ? "media IN (SELECT id FROM media WHERE owner=$1)"
            : "playlist IN (SELECT id FROM playlists WHERE owner=$1)";
      const columns = fields
        .split(" ")
        .map((k) =>
          (!config.secrets || !config.sections.includes("library")) &&
          ["address", "logo", "poster"].includes(k)
            ? "NULL AS " + k
            : k,
        );
      const rows = await q<Table>(
        "SELECT " + columns.join(",") + " FROM " + table + " WHERE " + filter,
        [owner],
      );
      for (const row of rows) {
        if (row.address) row.address = addresses.open(String(row.address));
        if (row.logo) row.logo = addresses.open(String(row.logo));
        if (row.poster) row.poster = addresses.open(String(row.poster));
        if (!config.sections.includes("activity") && table === "media")
          for (const key of activity) delete row[key];
      }
      member.tables[table] = rows;
    }
  }
  const result: Archive = {
    ...config,
    version: 1,
    kind: "server",
    created: new Date().toISOString(),
    accounts,
  };
  if (config.sections.includes("settings") && !config.username) {
    result.preferences = (
      await q<{ preferences: Archive["preferences"] }>("SELECT preferences FROM server_settings")
    )[0]?.preferences;
    result.settingsTemplates = await q("SELECT name,settings FROM settings_templates ORDER BY id");
    result.groups = await q("SELECT name,theme,preferences FROM appearance_groups ORDER BY id");
    result.templates = await q("SELECT name,mode,theme FROM appearance_templates ORDER BY id");
    result.defaultTheme = (
      await q<{ default_theme: Archive["defaultTheme"] }>(
        "SELECT default_theme FROM server_settings",
      )
    )[0]?.default_theme;
    result.addons = (
      await q<Archive["addons"]>("SELECT revision,personal,rules FROM addon_policy")
    )[0];
  }
  return result;
}
const activity = ["favorite", "seconds", "completed", "progress_updated", "live_watched"];
export async function restore(
  q: Query,
  data: Archive,
  selected: Selection["sections"],
  replace: boolean,
  secret: string,
) {
  const addresses = vault(secret);
  const use = (part: Selection["sections"][number]) =>
    selected.includes(part) && data.sections.includes(part);
  if (use("settings") && data.defaultTheme)
    await q("UPDATE server_settings SET default_theme=$1", [data.defaultTheme]);
  if (use("settings")) {
    for (const entry of data.groups ?? [])
      await q(
        "INSERT INTO appearance_groups(name,theme) VALUES($1,$2) ON CONFLICT(lower(name)) DO UPDATE SET theme=excluded.theme",
        [entry.name, entry.theme],
      );
    if (data.preferences)
      await q("UPDATE server_settings SET preferences=$1", [JSON.stringify(data.preferences)]);
    for (const entry of data.groups ?? [])
      if (entry.preferences)
        await q("UPDATE appearance_groups SET preferences=$1 WHERE lower(name)=lower($2)", [
          JSON.stringify(entry.preferences),
          entry.name,
        ]);
    for (const entry of data.settingsTemplates ?? [])
      await q(
        "INSERT INTO settings_templates(name,settings) VALUES($1,$2) ON CONFLICT(lower(name)) DO UPDATE SET settings=excluded.settings,revision=settings_templates.revision+1",
        [entry.name, JSON.stringify(entry.settings)],
      );
    for (const entry of data.templates ?? [])
      await q(
        `INSERT INTO appearance_templates(name,mode,theme) VALUES($1,$2,$3)
        ON CONFLICT(lower(name)) DO UPDATE SET mode=excluded.mode,theme=excluded.theme,revision=appearance_templates.revision+1`,
        [entry.name, entry.mode, entry.theme],
      );
  }
  if (use("settings") && data.addons) {
    await q("UPDATE addon_policy SET personal=$1,rules=$2,revision=revision+1", [
      data.addons.personal,
      JSON.stringify(data.addons.rules),
    ]);
    await q("DELETE FROM playbacks WHERE addon");
  }
  for (const member of data.accounts) {
    const [target] = await q<{ id: number; admin: boolean }>(
      "SELECT id,admin FROM accounts WHERE username=$1 FOR UPDATE",
      [member.username],
    );
    if (!target) throw new Failure(409, "Create matching accounts before restoring this backup");
    const owner = target.id;
    if (use("settings")) {
      await q("UPDATE accounts SET preferred_theme=$1 WHERE id=$2", [
        member.preferred_theme,
        owner,
      ]);
      if (!target.admin)
        await q(
          "UPDATE accounts SET locked_theme=$1,can_import=$2,can_record=$3,device_limit=$4,playback_limit=$5 WHERE id=$6",
          [
            member.locked_theme,
            member.can_import,
            member.can_record,
            member.device_limit,
            member.playback_limit,
            owner,
          ],
        );
      if (!target.admin && member.appearance !== undefined) {
        if (member.appearance === null && replace)
          await q("UPDATE accounts SET appearance_group=NULL WHERE id=$1", [owner]);
        if (member.appearance)
          await q(
            `UPDATE accounts SET appearance_group=g.id FROM appearance_groups g
           WHERE accounts.id=$1 AND lower(g.name)=lower($2)`,
            [owner, member.appearance],
          );
      }
    }
    const media = new Map<number, number>(),
      lists = new Map<number, number>(),
      groups = new Map<number, number>();
    const rebuild = use("library") && data.secrets;
    if (rebuild && replace) {
      if (
        !use("activity") &&
        (
          await q(
            "SELECT 1 FROM media WHERE owner=$1 AND (favorite OR seconds>0 OR completed OR live_watched IS NOT NULL) LIMIT 1",
            [owner],
          )
        ).length
      )
        throw new Failure(409, "Include activity or use Merge to preserve existing progress");
      for (const table of ["hidden_channels", "channel_groups", "playlists", "media"])
        await q("DELETE FROM " + table + " WHERE owner=$1", [owner]);
    }
    for (const [table, fields] of Object.entries(tables)) {
      if (!rebuild && table !== "media") continue;
      if (!use("library") && !use("activity")) continue;
      for (const raw of member.tables[table] ?? []) {
        const row = { ...raw };
        const id = Number(row.id);
        delete row.id;
        if (table === "media") {
          const fingerprint = row.address ? digest(owner + "|" + row.address) : row.fingerprint;
          const [found] = await q<{ id: number }>(
            "SELECT id FROM media WHERE fingerprint=$1 AND owner=$2",
            [fingerprint, owner],
          );
          if (found) {
            media.set(id, found.id);
            if (use("activity"))
              await q(
                "UPDATE media SET favorite=$1,seconds=$2,completed=$3,progress_updated=$4,revision=revision+1 WHERE id=$5",
                [row.favorite, row.seconds, row.completed, row.progress_updated, found.id],
              );
            continue;
          }
          if (!rebuild || !row.address) continue;
          if (!fingerprint) throw new Failure(400, "Missing media identity");
          row.fingerprint = fingerprint;
          row.address = addresses.seal(String(row.address));
          if (!use("activity")) for (const name of activity) delete row[name];
        }
        if (table === "playlists" || table === "channel_groups") {
          const [found] = await q<{ id: number }>(
            "SELECT id FROM " +
              table +
              " WHERE owner=$1 AND " +
              (table === "playlists" && row.quick ? "quick" : "name=$2"),
            table === "playlists" && row.quick ? [owner] : [owner, row.name],
          );
          if (found && !replace) {
            (table === "playlists" ? lists : groups).set(id, found.id);
            continue;
          }
        }
        for (const [field, map] of [
          ["media", media],
          ["playlist", lists],
          ["group_id", groups],
        ] as const)
          if (row[field] != null) {
            const mapped = map.get(Number(row[field]));
            if (!mapped) throw new Failure(400, "Missing backup reference");
            row[field] = mapped;
          }
        for (const field of ["logo", "poster"])
          if (row[field]) row[field] = addresses.seal(String(row[field]));
        const columns = fields.split(" ").filter((k) => Object.hasOwn(row, k));
        if (owned.includes(table)) {
          columns.push("owner");
          row.owner = owner;
        }
        const ids = ["playlists", "media", "channel_groups"].includes(table);
        const [saved] = await q<{ id: number }>(
          `INSERT INTO ${table}(${columns.join(",")}) VALUES(${columns.map((_, i) => "$" + (i + 1)).join(",")}) ${replace ? "" : "ON CONFLICT DO NOTHING"} ${ids ? "RETURNING id" : ""}`,
          columns.map((k) => row[k]),
        );
        if (ids && saved)
          (table === "playlists" ? lists : table === "media" ? media : groups).set(id, saved.id);
      }
    }
    // A rebuilt library gets new SQL IDs. Never retarget a missing shortcut
    // to another playlist with the old ID.
    function remap(
      name: string,
      value: z.infer<typeof record>["data"],
    ): z.infer<typeof record>["data"] {
      if (!rebuild || !value || typeof value !== "object") return value;
      if (name === "navigation" && Array.isArray(value)) {
        return value.map((tab) => {
          if (!tab || typeof tab !== "object" || Array.isArray(tab) || !tab.scope) return tab;
          return { ...tab, scope: remap("startGroup", tab.scope) };
        });
      }
      if ((name !== "startGroup" && name !== "startChannel") || Array.isArray(value)) return value;
      const scope = { ...value };
      if (scope.playlist) {
        const playlist = lists.get(Number(scope.playlist));
        if (!playlist) return name === "startGroup" ? {} : null;
        scope.playlist = playlist;
      }
      if (scope.channel) {
        const channel = media.get(Number(scope.channel));
        if (!channel) return null;
        scope.channel = channel;
      }
      return scope;
    }
    if (use("settings")) {
      if (replace) await q("DELETE FROM sync_policy WHERE owner=$1", [owner]);
      for (const row of member.locks)
        await q(
          "INSERT INTO sync_policy VALUES($1,$2,$3) ON CONFLICT(owner,name) DO UPDATE SET data=excluded.data",
          [owner, row.name, JSON.stringify(remap(row.name, row.data))],
        );
    }
    await q(
      "INSERT INTO sync_state(owner) VALUES($1) ON CONFLICT(owner) DO UPDATE SET epoch=gen_random_uuid()",
      [owner],
    );
    if (replace) {
      const previous = await q<{ name: string }>("SELECT name FROM sync_records WHERE owner=$1", [
        owner,
      ]);
      for (const { name } of previous)
        if (use(category(name)) && (name !== "vault" || data.secrets))
          await q("DELETE FROM sync_records WHERE owner=$1 AND name=$2", [owner, name]);
    }
    for (const record of member.records) {
      let { name, data: value } = record;
      if (!use(category(name))) continue;
      value = remap(name, value);
      if (name.startsWith("refresh:")) {
        const mapped = lists.get(Number(name.slice(8)));
        if (!mapped) continue;
        name = "refresh:" + mapped;
      }
      if (
        (name.startsWith("watch:") || name.startsWith("episode:")) &&
        value &&
        typeof value === "object" &&
        !Array.isArray(value)
      )
        value = { ...value, media: media.get(Number(value.media)) ?? 0 };
      await q(
        `WITH next AS (UPDATE sync_state SET cursor=cursor+1 WHERE owner=$1 RETURNING cursor)
 INSERT INTO sync_records SELECT $1,$2,cursor,$3 FROM next ON CONFLICT(owner,name) DO UPDATE SET revision=excluded.revision,data=excluded.data`,
        [owner, name, JSON.stringify(value)],
      );
    }
    await q("DELETE FROM playbacks WHERE device IN (SELECT id FROM sessions WHERE account=$1)", [
      owner,
    ]);
  }
}
