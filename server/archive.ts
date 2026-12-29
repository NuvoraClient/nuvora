import { createCipheriv, createDecipheriv, pbkdf2, randomBytes } from "node:crypto";
import { StringDecoder } from "node:string_decoder";
import { promisify } from "node:util";
import { z } from "zod";
import {
  addonFilters,
  connection,
  directLayout,
  endpoint,
  endpointProblem,
  proxyOnly,
} from "../core/connections.ts";
import { scheduledAt } from "../core/schedule.ts";
import { themes } from "../core/settings.ts";
import { portable, settingsTemplate, validRecord } from "../core/sync.ts";
import type { Query } from "../packages/database/index.ts";
import { portalReference } from "../packages/iptv/m3u.ts";
import { cloudPrefix, readCloudAddress } from "../packages/providers/cloud.ts";
import { type ArchiveStage, readArchive } from "./archive-stage.ts";
import { Failure } from "./failure.ts";
import { lockAssignments } from "./profiles.ts";
import { digest, vault } from "./security.ts";

const derive = promisify(pbkdf2);
export async function archiveKey(password: string, salt: Buffer = randomBytes(16)) {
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
  username: z.string().min(1).max(48).optional(),
});
export type Selection = z.infer<typeof options>;
const preference = z.enum(themes).nullable();
const record = z
  .strictObject({ name: z.string(), data: z.json() })
  .refine((r) => validRecord(r.name, r.data));
const groupName = z.string().min(1).max(48);
const preferences = z
  .record(z.string(), z.json())
  .refine((values) =>
    Object.entries(values).every(
      ([name, value]) =>
        Object.hasOwn(portable, name) && value !== null && validRecord(name, value),
    ),
  );
const group = z.strictObject({
  name: groupName,
  enforced: preferences.optional(),
  preferences: preferences.optional(),
  theme: z.enum(themes),
});
const template = z.strictObject({
  name: groupName,
  mode: z.enum(["preference", "lock"]),
  theme: preference,
});
const storedConnection = connection.omit({ profiles: true, revision: true }).extend({
  id: z.int().positive(),
  identity: z.uuid(),
  enabled: z.boolean(),
  personal: z.boolean(),
  layout: directLayout.optional(),
  addonHidden: addonFilters.optional(),
  endpoint,
});
const account = z.strictObject({
  identity: z.uuid().optional(),
  display: z.string().min(1).max(48).optional(),
  protected: z.boolean().optional(),
  grants: z
    .array(
      z.strictObject({
        login: z.string().max(48),
        settings: z.boolean(),
        sources: z.boolean(),
        // Older family archives included a per-grant recording flag.
        record: z.boolean().optional(),
      }),
    )
    .optional(),
  direct: z
    .array(
      z.strictObject({
        service: z.uuid(),
        ref: z.string().regex(/^[a-f0-9]{64}$/),
        revision: z.int(),
        favorite: z.boolean(),
        seconds: z.number(),
        completed: z.boolean(),
        visited: z.string().nullable(),
      }),
    )
    .optional(),
  retained: z
    .array(
      z.strictObject({
        content_ref: z.string().regex(/^[a-f0-9]{64}$/),
        title: z.string(),
        kind: z.string(),
        favorite: z.boolean(),
        seconds: z.number(),
        completed: z.boolean(),
        progress_updated: z.string().nullable(),
        live_watched: z.int().nullable(),
      }),
    )
    .optional(),
  avatar: z.string().max(24).optional(),
  connections: z.array(storedConnection).optional(),
  appearance: groupName.nullable().optional(),
  username: z.string().min(1).max(48),
  preferred_theme: preference,
  locked_theme: preference,

  records: z.array(record),
  locks: z.array(record).refine((rows) => rows.every((r) => Object.hasOwn(portable, r.name))),
  tables: z.record(
    z.string(),
    z.array(z.record(z.string(), z.union([z.string(), z.boolean(), z.number(), z.null()]))),
  ),
});
export const archive = options.extend({
  version: z.literal([1, 2]),
  kind: z.literal("server"),
  created: z.string(),
  enforced: preferences.optional(),
  defaultTheme: z.enum(themes).optional(),
  // Accept older encrypted archives without applying their retired addon rules.
  addons: z.unknown().optional(),
  groups: z.array(group).optional(),
  templates: z.array(template).optional(),
  preferences: preferences.optional(),
  settingsTemplates: z.array(settingsTemplate).optional(),
  accounts: z.array(account).min(1),
});
export type Archive = z.infer<typeof archive>;
type Table = Record<string, string | number | null | boolean>;
const tables = {
  playlists: "id name enabled quick revision handle display_position parts connection",
  media:
    "id fingerprint address content_ref title kind category provider duration visible channel_name channel_number channel_position favorite seconds completed progress_updated live_watched",
  channel_groups: "id name",
  playlist_items:
    "playlist media title kind category provider duration logo archive_days archive_zone series season episode connections usable",
  lineup: "playlist media kind code category",
  lineup_selection: "playlist kind code",
  group_order: "playlist kind category position",
  preferred_groups: "playlist kind category position",
  playlist_shows: "playlist ref title code category poster provider",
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
function* batches<T>(stage: ArchiveStage | undefined, index: number, field: string, rows?: T[]) {
  if (stage) yield* stage.batches<T>(index, field);
  else if (rows?.length) yield rows;
}
function* values<T>(groups: Iterable<T[]>) {
  for (const batch of groups) yield* batch;
}
function validate(data: unknown, stage?: ArchiveStage) {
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
  delete result.addons;
  const names = new Set<string>();
  for (const [index, member] of result.accounts.entries()) {
    for (const grant of member.grants ?? []) delete grant.record;
    if (member.display && member.display.toLowerCase() !== member.username) throw Error();
    if (names.has(member.username)) throw Error();
    if (stage) {
      for (const field of ["direct", "retained"] as const)
        for (const batch of stage.batches(index, field)) account.shape[field].parse(batch);
    }
    for (const rows of batches(stage, index, "records", member.records)) {
      if (stage) account.shape.records.parse(rows);
      if (rows.some((row) => !allowed(row.name, result))) throw Error();
    }
    names.add(member.username);
    if (!result.secrets && member.connections?.length) throw Error();
    for (const service of member.connections ?? []) {
      if (service.allProfiles && (service.personal || result.username)) throw Error();
      if (service.mode !== "full" && !service.expose) throw Error();
      if (
        (proxyOnly(service.kind) && service.mode !== "full") ||
        (service.kind === "stalker" && service.capacity !== 1) ||
        (["jellyfin", "emby", "plex"].includes(service.kind) &&
          service.endpoint.password !== undefined) ||
        endpointProblem(service.kind, service.endpoint, service.mode)
      )
        throw Error();
    }
    if (result.username && member.username !== result.username) throw Error();
    if (result.sections.includes("library") && Object.keys(tables).some((t) => !member.tables[t]))
      throw Error();
    if (result.sections.includes("activity") && !member.tables.media) throw Error();
    for (const [table, items] of Object.entries(member.tables)) {
      if (!Object.hasOwn(tables, table)) throw Error();
      const keys = tables[table as keyof typeof tables].split(" ");
      for (const rows of batches(stage, index, "tables/" + table, items)) {
        if (stage) account.shape.tables.valueType.parse(rows);
        for (const row of rows) {
          if (table === "playlist_items") delete row.recordable;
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
            if (address.startsWith(cloudPrefix)) {
              readCloudAddress(address);
              continue;
            }
            const url = new URL(address.startsWith("{") ? JSON.parse(address).url : address);
            if (
              (url.protocol !== "https:" &&
                !(
                  url.protocol === "http:" &&
                  member.connections?.some((c) => new URL(c.endpoint.url).origin === url.origin)
                )) ||
              url.username ||
              url.password
            )
              throw Error();
          }
        }
      }
    }
  }
  return result;
}

export async function stageArchive(
  stage: ArchiveStage,
  source: { file: string } | { path: string },
  password: string,
) {
  try {
    const { data, fingerprint } = await readArchive(stage, source, password, archiveKey);
    return { data: validate(data, stage), fingerprint };
  } catch (error) {
    if (error instanceof Failure) throw error;
    throw new Failure(400, "Check the passphrase, archive version and file integrity");
  }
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
// Keep the version 2 envelope byte-compatible with existing clients. The decoder
// carries incomplete triples across chunks, so only the last chunk has padding.
export async function* encryptedArchive(
  q: Query,
  config: Selection,
  secret: string,
  { salt, key }: Key,
) {
  const nonce = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, nonce);
  cipher.setAAD(header);
  const base64 = new StringDecoder("base64");
  yield base64.write(Buffer.concat([header, salt, nonce]));
  let bytes = header.length + salt.length + nonce.length + 16;
  for await (const chunk of archiveChunks(q, config, secret)) {
    bytes += Buffer.byteLength(chunk);
    if (bytes > 96 * 1024 * 1024)
      throw new Failure(413, "Choose fewer backup sections or one member");
    const text = base64.write(cipher.update(chunk, "utf8"));
    if (text) yield text;
  }
  yield base64.end(Buffer.concat([cipher.final(), cipher.getAuthTag()]));
}

// For in-memory fixtures. Production exports go directly to the private temporary file.
export async function collect(q: Query, config: Selection, secret: string): Promise<Archive> {
  let text = "";
  for await (const chunk of archiveChunks(q, config, secret)) text += chunk;
  return JSON.parse(text);
}

// Consume one cursor at a time inside the caller's transaction. On failure a
// rollback closes the cursor even if a file write failed during a yield.
async function* rows<T>(
  q: Query,
  sql: string,
  owner: number,
  transform: (row: T) => boolean = () => true,
) {
  await q("DECLARE backup_rows NO SCROLL CURSOR FOR " + sql, [owner]);
  yield "[";
  let comma = "";
  for (;;) {
    const batch = await q<T>("FETCH FORWARD 128 FROM backup_rows");
    const kept = batch.filter(transform);
    if (kept.length) {
      yield comma + JSON.stringify(kept).slice(1, -1);
      comma = ",";
    }
    if (batch.length < 128) break;
  }
  await q("CLOSE backup_rows");
  yield "]";
}

async function* archiveChunks(q: Query, config: Selection, secret: string) {
  const addresses = vault(secret);
  const accounts = await q<z.infer<typeof account> & { id: number }>(
    `SELECT p.id,p.identity,p.name AS display,p.pin IS NOT NULL AS protected,p.avatar,lower(p.name) AS username,(SELECT name FROM appearance_groups WHERE id=p.appearance_group) AS appearance,p.preferred_theme,p.locked_theme FROM profiles p WHERE ($1::text IS NULL OR lower(p.name)=$1) ORDER BY p.id FOR UPDATE OF p`,
    [config.username ?? null],
  );
  if (!accounts.length) throw new Failure(404, "Profile not found");
  const result: Omit<Archive, "accounts"> = {
    ...config,
    version: 2,
    kind: "server",
    created: new Date().toISOString(),
  };
  if (config.sections.includes("settings") && !config.username) {
    result.enforced = (
      await q<{ enforced: Archive["enforced"] }>("SELECT enforced FROM server_settings")
    )[0]?.enforced;
    result.preferences = (
      await q<{ preferences: Archive["preferences"] }>("SELECT preferences FROM server_settings")
    )[0]?.preferences;
    result.settingsTemplates = await q("SELECT name,settings FROM settings_templates ORDER BY id");
    result.groups = await q(
      "SELECT name,theme,preferences,enforced FROM appearance_groups ORDER BY id",
    );
    result.templates = await q("SELECT name,mode,theme FROM appearance_templates ORDER BY id");
    result.defaultTheme = (
      await q<{ default_theme: Archive["defaultTheme"] }>(
        "SELECT default_theme FROM server_settings",
      )
    )[0]?.default_theme;
  }
  yield JSON.stringify(result).slice(0, -1);
  let separator = ',"accounts":[';
  for (const { id: owner, ...member } of accounts) {
    if (config.sections.includes("settings"))
      member.grants = await q(
        `SELECT a.username AS login,x.settings,x.sources FROM profile_access x JOIN accounts a ON x.account=a.id WHERE x.profile=$1 ORDER BY a.id`,
        [owner],
      );
    if (
      config.secrets &&
      (config.sections.includes("providers") || config.sections.includes("library"))
    ) {
      const rows = await q<z.infer<typeof storedConnection> & { secret: string }>(
        `SELECT c.addon_disabled AS "addonDisabled", x.addon_hidden AS "addonHidden", c.id,c.identity,c.label,c.kind,c.mode,c.capacity,(c.all_profiles AND $2) AS "allProfiles",c.parts,c.provider_progress AS "providerProgress",c.hours,c.guide_hours AS "guideHours",c.refresh_schedule AS schedule,c.guide_schedule AS "guideSchedule",c.lan,c.expose,c.owner IS NOT NULL AS personal,c.secret,x.enabled,x.direct_layout AS layout
      FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.profile=$1 ORDER BY c.id`,
        [owner, !config.username],
      );
      member.connections = rows.map(({ secret, ...rest }) => ({
        ...rest,
        endpoint: endpoint.parse(JSON.parse(addresses.open(secret))),
      }));
    }
    member.locks = config.sections.includes("settings")
      ? await q("SELECT name,data FROM sync_policy WHERE owner=$1", [owner])
      : [];
    yield separator + JSON.stringify(member).slice(0, -1);
    separator = ",";
    if (config.sections.includes("activity")) {
      yield ',"direct":';
      yield* rows(
        q,
        "SELECT service,ref,revision,favorite,seconds,completed,visited::text FROM direct_activity WHERE owner=$1",
        owner,
      );
      yield ',"retained":';
      yield* rows(
        q,
        "SELECT content_ref,title,kind,favorite,seconds,completed,progress_updated::text,live_watched FROM retained_activity WHERE owner=$1",
        owner,
      );
    }
    yield ',"records":';
    yield* rows<z.infer<typeof record>>(
      q,
      "SELECT name,data FROM sync_records WHERE owner=$1 AND data IS NOT NULL ORDER BY revision",
      owner,
      (row) => allowed(row.name, config),
    );
    yield ',"tables":{';
    let comma = "";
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
      yield comma + JSON.stringify(table) + ":";
      comma = ",";
      yield* rows<Table>(
        q,
        "SELECT " + columns.join(",") + " FROM " + table + " WHERE " + filter,
        owner,
        (row) => {
          if (row.address) row.address = addresses.open(String(row.address));
          if (row.logo) row.logo = addresses.open(String(row.logo));
          if (row.poster) row.poster = addresses.open(String(row.poster));
          if (!config.sections.includes("activity") && table === "media")
            for (const key of activity) delete row[key];
          return true;
        },
      );
    }
    yield "}}";
  }
  yield "]}";
}
const activity = ["favorite", "seconds", "completed", "progress_updated", "live_watched"];
export async function restore(
  q: Query,
  data: Archive,
  selected: Selection["sections"],
  replace: boolean,
  secret: string,
  stage?: ArchiveStage,
) {
  const addresses = vault(secret);
  const use = (part: Selection["sections"][number]) =>
    selected.includes(part) && data.sections.includes(part);
  if (use("providers") || use("library")) await lockAssignments(q);
  if (use("settings") && data.defaultTheme)
    await q("UPDATE server_settings SET default_theme=$1", [data.defaultTheme]);
  if (use("settings")) {
    if (data.enforced)
      await q("UPDATE server_settings SET enforced=$1", [JSON.stringify(data.enforced)]);
    for (const entry of data.groups ?? [])
      await q(
        "INSERT INTO appearance_groups(name,theme,enforced) VALUES($1,$2,$3) ON CONFLICT(lower(name)) DO UPDATE SET theme=excluded.theme,enforced=excluded.enforced",
        [entry.name, entry.theme, JSON.stringify(entry.enforced ?? {})],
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
  for (const [index, member] of data.accounts.entries()) {
    const tableRows = (name: string) =>
      values(batches(stage, index, "tables/" + name, member.tables[name]));
    const ids = (name: string) => stage?.ids(index + "/" + name) ?? new Map<number, number>();
    const [target] = await q<{ id: number }>(
      "SELECT p.id FROM profiles p WHERE lower(p.name)=$1 FOR UPDATE OF p",
      [member.username],
    );
    if (!target) throw new Failure(409, "Create matching profiles before restoring this backup");
    const owner = target.id;
    const services = new Map<number, number>();
    if (use("activity")) {
      if (replace) await q("DELETE FROM direct_activity WHERE owner=$1", [owner]);
      for (const rows of batches(stage, index, "direct", member.direct))
        await q(
          "INSERT INTO direct_activity SELECT $1,service,ref,revision,favorite,seconds,completed,visited FROM jsonb_populate_recordset(NULL::direct_activity,$2::jsonb) ON CONFLICT DO NOTHING",
          [owner, JSON.stringify(rows)],
        );
      if (replace) await q("DELETE FROM retained_activity WHERE owner=$1", [owner]);
      for (const rows of batches(stage, index, "retained", member.retained))
        await q(
          `INSERT INTO retained_activity(owner,content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched)
      SELECT $1,content_ref,title,kind,favorite,seconds,completed,progress_updated,live_watched FROM jsonb_populate_recordset(NULL::retained_activity,$2::jsonb) ON CONFLICT DO NOTHING`,
          [owner, JSON.stringify(rows)],
        );
    }
    if (use("providers") || use("library")) {
      for (const row of member.connections ?? []) {
        const [service] = await q<{ id: number; owner: number | null }>(
          `INSERT INTO connections(identity,label,kind,secret,mode,expose,lan,capacity,owner,hours,guide_hours,all_profiles,parts,provider_progress,addon_disabled,refresh_schedule,guide_schedule,refresh_due,guide_due)
          VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15::jsonb,$16::jsonb,$17::jsonb,$18,$19)
          ON CONFLICT(identity) DO UPDATE SET identity=excluded.identity RETURNING id,owner`,
          [
            row.identity,
            row.label,
            row.kind,
            addresses.seal(JSON.stringify(row.endpoint)),
            row.mode,
            row.expose,
            row.lan,
            row.capacity,
            row.personal ? owner : null,
            row.hours,
            row.guideHours,
            row.allProfiles,
            row.parts,
            row.providerProgress,
            JSON.stringify(row.addonDisabled ?? []),
            row.schedule ? JSON.stringify(row.schedule) : null,
            row.guideSchedule ? JSON.stringify(row.guideSchedule) : null,
            scheduledAt(row.schedule),
            scheduledAt(row.guideSchedule),
          ],
        );
        if (!service || service.owner !== (row.personal ? owner : null))
          throw new Failure(409, "Restore connection owner mismatch");
        services.set(row.id, service.id);
        if (row.allProfiles)
          await q(
            `INSERT INTO profile_connections(profile,connection)
          SELECT p.id,c.id FROM profiles p CROSS JOIN connections c WHERE c.id=$1 AND c.all_profiles ON CONFLICT DO NOTHING`,
            [service.id],
          );
        await q(
          "INSERT INTO profile_connections(profile,connection,enabled,direct_layout,addon_hidden) VALUES($1,$2,$3,$4::jsonb,$5::jsonb) ON CONFLICT(profile,connection) DO UPDATE SET enabled=excluded.enabled,direct_layout=excluded.direct_layout,addon_hidden=excluded.addon_hidden",
          [
            owner,
            service.id,
            row.enabled,
            JSON.stringify(row.layout ?? {}),
            JSON.stringify(row.addonHidden ?? []),
          ],
        );
      }
    }
    if (member.avatar && use("settings"))
      await q("UPDATE profiles SET avatar=$1 WHERE id=$2", [member.avatar, owner]);
    if (use("settings")) {
      await q(
        "UPDATE profiles SET preferred_theme=$1,locked_theme=$2,appearance_group=(SELECT id FROM appearance_groups WHERE lower(name)=lower($3)) WHERE id=$4",
        [member.preferred_theme, member.locked_theme, member.appearance ?? null, owner],
      );
      // Restoring profile preferences must never edit login permissions or limits.
      await q(
        "UPDATE accounts SET preferred_theme=$1,locked_theme=$2,appearance_group=(SELECT appearance_group FROM profiles WHERE id=$3) WHERE id=(SELECT created_for FROM profiles WHERE id=$3)",
        [member.preferred_theme, member.locked_theme, owner],
      );
    }
    const media = ids("media"),
      lists = ids("lists"),
      groups = ids("groups");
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
    const managed = ids("managed");
    for (const row of tableRows("playlists"))
      if (row.connection != null) managed.set(Number(row.id), Number(row.connection));
    const links = ids("links");
    for (const row of tableRows("playlist_items")) {
      const connection = managed.get(Number(row.playlist));
      if (connection) links.set(Number(row.media), connection);
    }
    for (const [table, fields] of Object.entries(tables)) {
      if (!rebuild && table !== "media") continue;
      if (!use("library") && !use("activity")) continue;
      // Activity-only backups usually match existing rows. Update a whole batch
      // in one round trip, retaining sequential semantics for duplicate keys.
      if (stage && table === "media" && !rebuild) {
        for (const rows of stage.batches<Table>(index, "tables/media")) {
          const changes = rows.map((row) => {
            const service = services.get(links.get(Number(row.id)) ?? 0);
            const fingerprint = row.address
              ? digest(owner + "|" + (service ? service + "|" : "") + row.address)
              : row.fingerprint;
            return {
              id: row.id,
              fingerprint,
              favorite: row.favorite,
              seconds: row.seconds,
              completed: row.completed,
              progress_updated: row.progress_updated,
            };
          });
          const unique = new Set(changes.map((r) => r.fingerprint)).size === changes.length;
          for (const group of unique ? [changes] : changes.map((change) => [change])) {
            const matches = await q<{ old: number; id: number }>(
              use("activity")
                ? `UPDATE media m SET favorite=b.favorite,seconds=b.seconds,completed=b.completed,
                 progress_updated=b.progress_updated,revision=m.revision+1
                 FROM jsonb_populate_recordset(NULL::media,$2::jsonb) b
                 WHERE m.owner=$1 AND m.fingerprint=b.fingerprint RETURNING b.id AS old,m.id`
                : `SELECT b.id AS old,m.id FROM media m JOIN jsonb_populate_recordset(NULL::media,$2::jsonb) b
                 ON m.fingerprint=b.fingerprint WHERE m.owner=$1`,
              [owner, JSON.stringify(group)],
            );
            for (const match of matches) media.set(match.old, match.id);
          }
        }
        continue;
      }
      for (const raw of tableRows(table)) {
        const row = { ...raw };
        const id = Number(row.id);
        delete row.id;
        if (table === "media") {
          const service = services.get(links.get(id) ?? 0);
          const fingerprint = row.address
            ? digest(owner + "|" + (service ? service + "|" : "") + row.address)
            : row.fingerprint;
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
        if (table === "playlists" && row.connection != null) {
          const mapped = services.get(Number(row.connection));
          if (!mapped) throw new Failure(409, "Missing managed connection");
          row.connection = mapped;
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
      if ((name === "channelFormats" || name === "backupChannels") && !Array.isArray(value)) {
        const mapped: Record<string, z.infer<typeof record>["data"]> = {};
        for (const [key, entry] of Object.entries(value)) {
          const id = media.get(Number(key));
          if (!id) continue;
          if (name === "channelFormats") mapped[id] = entry;
          else if (entry && typeof entry === "object" && !Array.isArray(entry)) {
            const target = media.get(Number(entry.id));
            const list = entry.playlist ? lists.get(Number(entry.playlist)) : 0;
            if (target && list !== undefined)
              mapped[id] = { ...entry, id: target, ...(entry.playlist ? { playlist: list } : {}) };
          }
        }
        return mapped;
      }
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
    // A push from the previous epoch is rejected before reading receipts.
    await q("DELETE FROM sync_receipts WHERE owner=$1", [owner]);
    await q("DELETE FROM sync_writers WHERE owner=$1", [owner]);
    if (replace) {
      await q(
        "DECLARE old_records NO SCROLL CURSOR FOR SELECT name FROM sync_records WHERE owner=$1",
        [owner],
      );
      for (;;) {
        const previous = await q<{ name: string }>("FETCH FORWARD 128 FROM old_records");
        if (!previous.length) break;
        for (const { name } of previous)
          if (use(category(name)) && (name !== "vault" || data.secrets))
            await q("DELETE FROM sync_records WHERE owner=$1 AND name=$2", [owner, name]);
      }
      await q("CLOSE old_records");
    }
    for (const record of values(batches(stage, index, "records", member.records))) {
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
    await q("DELETE FROM playbacks WHERE device IN (SELECT id FROM sessions WHERE profile=$1)", [
      owner,
    ]);
  }
}
