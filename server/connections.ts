import type { FastifyInstance } from "fastify";
import { z } from "zod";
import {
  type Connection,
  cloudFiles,
  connection,
  endpoint,
  endpointProblem,
  isIndexed,
  isMetadata,
  isPlaylist,
  kinds,
  proxyOnly,
} from "../core/connections.ts";
import type { Source } from "../core/media.ts";
import { scheduledAt } from "../core/schedule.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { parsePlaylist } from "../packages/iptv/m3u.ts";
import { xmltv } from "../packages/iptv/xmltv.ts";
import { cloud } from "../packages/providers/cloud.ts";
import { feed, feedUrl, libraryFeed, testFeed } from "../packages/providers/feeds.ts";
import { mediaLogin } from "../packages/providers/media-login.ts";
import { testMetadata } from "../packages/providers/metadata.ts";
import { shareFiles } from "../packages/providers/smb.ts";
import { portalSession } from "../packages/providers/stalker.ts";
import {
  type ProviderJson,
  ProviderStatus,
  providerAddress,
  providerJson,
} from "../packages/providers/transport.ts";
import {
  XtreamAccountError,
  XtreamUnavailable,
  xtreamCatalog,
  xtreamEpisodes,
} from "../packages/providers/xtream.ts";
import { declarationFor, inspectAddon } from "./addon-resources.ts";
import { describeError } from "./diagnostics.ts";
import { Failure } from "./failure.ts";
import { publishGuide } from "./guide.ts";
import { ingest, retainActivity } from "./library.ts";
import { change } from "./playlists.ts";
import { plexEndpoint, registerPlex } from "./plex.ts";
import { type Auth, audit, lockAssignments } from "./profiles.ts";
import { digest, matches, token, type vault } from "./security.ts";

const idOf = (params: unknown) => {
  const v = z.object({ id: z.coerce.number().int().positive() }).safeParse(params);
  if (!v.success) throw new Failure(400, "Invalid connection");
  return v.data.id;
};
type Vault = ReturnType<typeof vault>;
type Stored = Omit<Connection, "endpoint"> & { secret: string };
const fields = `c.id,c.addon_disabled AS "addonDisabled",c.label,c.kind,c.mode,c.all_profiles AS "allProfiles",c.capacity,c.revision,c.owner,c.lan,c.expose,c.parts,c.provider_progress AS "providerProgress",c.hours,c.guide_hours AS "guideHours",c.refresh_schedule AS schedule,c.guide_schedule AS "guideSchedule",c.refreshed,c.guided,c.last_error AS "lastError"`;
const list = `SELECT ${fields},ARRAY(SELECT profile FROM profile_connections WHERE connection=c.id ORDER BY profile) AS profiles`;
const unavailable = () => new Failure(404, "Connection unavailable");

export function decrypt(secret: string, open: Vault["open"]) {
  return endpoint.parse(JSON.parse(open(secret)));
}
async function load(q: Query, id: number, open: Vault["open"]) {
  const [row] = await q<Stored & { identity: string }>(
    list + ",c.identity,c.secret FROM connections c WHERE c.id=$1",
    [id],
  );
  if (!row) throw unavailable();
  return { ...row, endpoint: decrypt(row.secret, open) };
}

// Only fixed descriptions may reach the Dashboard or persisted refresh status.
// Upstream errors and provider messages can include the complete credential URL.
function xtreamProblem(error: unknown) {
  if (error instanceof XtreamAccountError) return error.message;
  if (error instanceof ProviderStatus)
    return (
      `Xtream returned HTTP ${error.status}. ` +
      ([401, 403].includes(error.status)
        ? "Check the account and provider access rules."
        : "Check the server address and API availability.")
    );
  if (!(error instanceof Error)) return;
  if (error.name === "AbortError" || error.message === "Provider timed out")
    return "The Xtream request timed out.";
  if (error.message === "Provider response too large")
    return "An Xtream catalog exceeded the 512 MiB limit. Reduce the catalog size at the provider.";
  if (error.message === "Unsafe provider redirect")
    return "Xtream redirected to an insecure address. Check the provider’s final HTTPS URL.";
  if (error.message === "Address unavailable")
    return "The address is blocked. Check the connection’s server LAN permission and DNS.";
  if (error.message === "Invalid Xtream playlist")
    return "This address returned neither an Xtream account nor an M3U playlist. Check the Xtream server address.";
  if (error.message === "Invalid Xtream catalog" || error instanceof SyntaxError)
    return "Xtream returned an invalid catalog. Check the selected content types.";
  switch ((error as NodeJS.ErrnoException).code) {
    case "ENOTFOUND":
    case "EAI_AGAIN":
      return "Nuvora Server could not resolve the provider hostname.";
    case "ECONNRESET":
    case "ERR_STREAM_PREMATURE_CLOSE":
      return "The Xtream server closed the connection before the response finished.";
    case "ETIMEDOUT":
      return "The Xtream request timed out.";
    case "EHOSTUNREACH":
    case "ENETUNREACH":
      return "Nuvora Server cannot reach the Xtream server’s network.";
    case "ECONNREFUSED":
      return "The provider refused the connection. Check the address and port.";
    case "UNABLE_TO_GET_ISSUER_CERT_LOCALLY":
    case "SELF_SIGNED_CERT_IN_CHAIN":
    case "UNABLE_TO_VERIFY_LEAF_SIGNATURE":
    case "ERR_TLS_CERT_ALTNAME_INVALID":
    case "CERT_HAS_EXPIRED":
    case "DEPTH_ZERO_SELF_SIGNED_CERT":
      return "Nuvora Server could not verify the provider’s HTTPS certificate.";
  }
}

function guideProblem(error: unknown) {
  if (!(error instanceof Error)) return;
  switch (error.message) {
    case "No matching guide entries":
      return "No guide entries matched the imported channels.";
    case "Feed too large":
    case "Guide too large":
      return "The XMLTV guide exceeded 512 MiB.";
    case "DTD disabled":
      return "The guide contains an unsupported document type.";
    case "Invalid XMLTV":
    case "Incomplete or invalid guide":
      return "The XMLTV guide is empty or malformed.";
  }
  if ((error as NodeJS.ErrnoException).code === "ERR_ENCODING_INVALID_ENCODED_DATA")
    return "The XMLTV guide is not valid UTF-8.";
}

export async function refreshConnection(
  db: Database,
  box: Vault,
  id: number,
  force = true,
  request: ProviderJson = providerJson,
) {
  const [claim] = await db.query<{
    kind: string;
    revision: number;
    playlist: boolean;
    guide: boolean;
    schedule: Connection["schedule"];
    guideSchedule: Connection["guideSchedule"];
  }>(
    `UPDATE connections SET lease=now()+interval '30 minutes',last_error=null
 WHERE id=$1 AND mode<>'direct' AND kind=ANY($3::text[]) AND (lease IS NULL OR lease<now() OR ($2 AND last_error IS NOT NULL)) RETURNING kind,revision,refresh_schedule AS schedule,guide_schedule AS "guideSchedule",
 (hours>0 AND COALESCE(refresh_due,refreshed+hours*interval '1 hour','-infinity')<=now()) AS playlist,
 (guide_hours>0 AND COALESCE(guide_due,guided+guide_hours*interval '1 hour','-infinity')<=now()) AS guide`,
    [id, force, kinds.filter(isIndexed)],
  );
  if (!claim) throw new Failure(409, "This connection is busy or uses device browsing");
  const uploads: string[] = [];
  let phase = "preparing the profile import";
  try {
    const service = await load(db.query, id, box.open);
    const url = feedUrl(service, true);
    if (!service.profiles.length) throw new Failure(409, "Assign a profile first");
    const rows = await db.query<{ owner: number; id: number | null; revision: number | null }>(
      `SELECT x.profile AS owner,p.id,p.revision FROM profile_connections x LEFT JOIN playlists p ON x.connection=p.connection AND p.owner=x.profile WHERE x.connection=$1 ORDER BY x.profile`,
      [id],
    );
    const needs = rows.filter((p) => force || claim.playlist || !p.id);
    if (needs.length) {
      for (const row of needs) {
        const upload = token();
        await db.query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)", [
          row.owner,
          upload,
        ]);
        uploads.push(upload);
      }
      // Parse the provider feed once. Each profile still gets its own encrypted
      // stage, fingerprints, selections and activity. Memory is bounded by a batch.
      const source = async function* () {
        if (service.kind === "xtream") {
          phase = "reading the Xtream player API";
          let started = false;
          try {
            for await (const row of xtreamCatalog(service, service.parts)) {
              started = true;
              yield row;
            }
            return;
          } catch (error) {
            if (
              started ||
              !(
                error instanceof XtreamUnavailable ||
                (error instanceof ProviderStatus && ![401, 403, 429].includes(error.status))
              )
            )
              throw error;
            phase = "reading the fallback M3U export";
            yield* parsePlaylist(libraryFeed(service), { skipped: 0 }, false, true);
            if (!count && !files.length) throw new Error("Invalid Xtream playlist");
            return;
          }
        }
        if (service.kind === "smb") {
          yield* shareFiles(service);
        } else if (cloudFiles(service.kind)) {
          yield* cloud(service, request, AbortSignal.timeout(600000)).list();
        } else if (service.kind === "stalker") {
          const portal = await portalSession(service, AbortSignal.timeout(60000));
          yield* portal.playlist(service.identity);
        } else {
          yield* parsePlaylist(libraryFeed(service), { skipped: 0 }, false, true);
        }
      };
      const files: Source[] = [];
      let count = 0;
      async function flush() {
        if (!files.length) return;
        const reading = phase;
        phase = "staging playlist entries";
        for (const [index, target] of needs.entries()) {
          const result = await ingest(
            db,
            target.owner,
            { files },
            box.seal,
            uploads[index],
            false,
            service.parts,
            id,
            service.kind,
          );
          if (!index) count += result.processed;
        }
        files.length = 0;
        phase = reading;
      }
      for await (const item of source()) {
        files.push(item);
        if (files.length === 500) await flush();
      }
      await flush();
      phase = "saving the playlist";
      if (!count && !cloudFiles(service.kind))
        throw new Failure(422, "No titles found for the selected content types");
      for (const [index, row] of needs.entries()) {
        const upload = uploads[index] as string,
          parts = service.parts;
        await change(
          db,
          row.owner,
          row.id ?? undefined,
          row.revision
            ? { revision: row.revision, upload, parts }
            : { name: service.label, upload, parts },
          id,
        );
      }
    }
    // Each playlist is already committed. A guide retry must not fetch the catalog again.
    phase = "loading the XMLTV guide";
    const guides = rows.filter((p) => force || claim.guide || !p.id).map((p) => p.owner);
    if (url && service.parts & 1 && guides.length) {
      const lists = await db.query<{ owner: number; id: number; revision: number }>(
        "SELECT owner,id,revision FROM playlists WHERE connection=$1 AND owner=ANY($2::int[]) ORDER BY owner",
        [id, guides],
      );
      const first = lists[0];
      if (first)
        await publishGuide(
          db,
          first.owner,
          first.id,
          first.revision,
          xmltv(feed(service, url)),
          box.seal,
          false,
          lists,
        );
    }
    await db.query(
      `UPDATE connections SET lease=null,last_error=null,refreshed=CASE WHEN $2 THEN now() ELSE refreshed END,
 guided=CASE WHEN $3 THEN now() ELSE guided END,
 refresh_due=CASE WHEN $2 THEN $4 ELSE refresh_due END,
 guide_due=CASE WHEN $3 THEN $5 ELSE guide_due END WHERE id=$1`,
      [
        id,
        force || claim.playlist,
        force || claim.guide,
        scheduledAt(claim.schedule),
        scheduledAt(claim.guideSchedule),
      ],
    );
    return { ok: true };
  } catch (error) {
    const detail =
      (phase === "loading the XMLTV guide" ? guideProblem(error) : undefined) ??
      (claim.kind === "xtream" ? xtreamProblem(error) : undefined);
    const savedError =
      claim.kind !== "xtream"
        ? (detail ?? "Refresh failed")
        : (detail ??
          (error instanceof Failure &&
          error.message === "No titles found for the selected content types"
            ? error.message
            : `Refresh failed while ${phase}.`));
    await db.query(
      `UPDATE connections SET lease=now()+interval '5 minutes',last_error=$2,
       refreshed=CASE WHEN $3 THEN now() ELSE refreshed END,refresh_due=CASE WHEN $3 THEN $5 ELSE refresh_due END WHERE id=$1 AND revision=$4`,
      [
        id,
        savedError,
        phase === "loading the XMLTV guide" && (claim.playlist || force),
        claim.revision,
        scheduledAt(claim.schedule),
      ],
    );
    if (error instanceof Failure) throw error;
    if (detail) throw new Failure(502, detail, { cause: error });
    throw new Failure(
      502,
      claim.kind === "xtream"
        ? savedError
        : "Refresh failed. Check credentials, endpoint and network access.",
      { cause: error },
    );
  } finally {
    if (uploads.length)
      await db.query("DELETE FROM playlist_uploads WHERE token=ANY($1::text[])", [uploads]);
  }
}
export function registerConnections(
  app: FastifyInstance,
  db: Database,
  auth: Auth,
  scoped: Auth,
  box: Vault,
  request: ProviderJson,
) {
  // Return labels and opaque picker keys only. Load manifests separately so a slow
  // addon cannot block editing the order of every other provider.
  app.get("/api/admin/setting-sources", async (req) => {
    await auth(req, true);
    const parsed = z
      .object({ profile: z.coerce.number().int().positive().optional() })
      .safeParse(req.query);
    if (!parsed.success) throw unavailable();
    const profile = parsed.data.profile;
    const rows = await db.query<
      Pick<Connection, "id" | "kind" | "label" | "mode" | "parts"> & { disabled: string[] }
    >(
      `SELECT c.id,c.kind,c.label,c.mode,c.parts,c.addon_disabled || coalesce(x.addon_hidden,'[]'::jsonb) AS disabled
       FROM connections c LEFT JOIN profile_connections x ON x.connection=c.id AND x.profile=$1
       WHERE CASE WHEN $1::integer IS NULL THEN c.owner IS NULL ELSE x.enabled END ORDER BY c.id`,
      [profile ?? null],
    );
    const options: {
      label: string;
      metadata?: string;
      order?: string;
      addon?: number;
      disabled?: string[];
    }[] = [];
    for (const { id, kind, label, mode, disabled, parts } of rows) {
      if (isMetadata(kind)) options.push({ label, metadata: "managed:" + id });
      else if (kind === "addon") options.push({ label, addon: id, disabled });
      else {
        if (isPlaylist(kind) && !(parts & 6)) continue;
        const origin = isPlaylist(kind)
          ? "PLAYLIST"
          : kind === "debrid" || cloudFiles(kind)
            ? "CLOUD"
            : kind === "smb" || kind === "webdav"
              ? "FOLDER"
              : "SERVER";
        options.push({
          label,
          order: origin + ":" + (mode === "direct" ? "direct-" : "connection-") + id,
        });
      }
    }
    if (profile) {
      const playlists = await db.query<{ id: number; name: string }>(
        "SELECT id,name FROM playlists WHERE owner=$1 AND enabled AND connection IS NULL ORDER BY id",
        [profile],
      );
      for (const row of playlists)
        options.push({ label: row.name, order: "PLAYLIST:playlist-" + row.id });
    }
    return options;
  });
  app.get("/api/admin/setting-sources/:id", async (req) => {
    await auth(req, true);
    const source = await load(db.query, idOf(req.params), box.open);
    if (source.kind !== "addon") throw unavailable();
    const info = await declarationFor(source, request);
    const supports = (name: string, type: string) =>
      info.resources.some(
        (entry) =>
          (typeof entry === "string" ? entry : entry.name) === name &&
          (typeof entry === "string" ? info.types : entry.types).includes(type),
      );
    return {
      meta: supports("meta", "movie") || supports("meta", "series"),
      movie: supports("stream", "movie"),
      series: supports("stream", "series"),
    };
  });
  app.post("/api/admin/connections/inspect-addon", async (req) => {
    await auth(req, true);
    const r = z
      .object({ id: z.int().optional(), endpoint: endpoint.optional(), lan: z.boolean() })
      .safeParse(req.body);
    if (!r.success) throw unavailable();
    const existing = r.data.id ? await load(db.query, r.data.id, box.open) : undefined;
    const address = r.data.endpoint ?? (existing?.kind === "addon" ? existing.endpoint : undefined);
    if (!address || !new URL(address.url).pathname.endsWith("/manifest.json")) throw unavailable();
    try {
      const info = await inspectAddon(
        { kind: "addon", endpoint: address, lan: r.data.lan },
        request,
      );
      return { ...info, playlist: Boolean(address.playlist) };
    } catch (e) {
      if (e instanceof Failure) throw e;
      throw new Failure(502, "Check your addon manifest and configuration", { cause: e });
    }
  });
  const pending = new Map<string, Promise<{ episodes: number }>>();
  app.post("/api/playlists/:id/shows/:ref/episodes", async (req) => {
    const user = await scoped(req),
      playlist = idOf(req.params),
      ref = (req.params as { ref: string }).ref;
    if (!/^\d{1,15}$/.test(ref)) throw unavailable();
    const [show] = await db.query<{
      revision: number;
      connection: number;
      title: string;
      code: string;
      category: string;
    }>(
      `SELECT p.revision,p.connection,t.title,t.code,t.category,t.provider FROM playlist_shows t JOIN playlists p ON t.playlist=p.id JOIN connections c ON c.id=p.connection JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
        WHERE p.id=$1 AND p.owner=$2 AND p.enabled AND x.enabled AND c.kind='xtream' AND c.mode<>'direct' AND t.ref=$3
        AND (NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code='')
        OR EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=p.id AND kind='episode' AND code=t.code))`,
      [playlist, user.id, ref],
    );
    if (!show) throw unavailable();
    const series = "xtream/" + show.connection + "/" + ref;
    const key = [user.id, playlist, show.revision, ref].join("/");
    const run = async () => {
      const [hit] = await db.query<{ count: number }>(
        "SELECT count(*)::int AS count FROM playlist_items WHERE playlist=$1 AND series=$2",
        [playlist, digest(user.id + "|" + series)],
      );
      if (hit?.count) return { episodes: hit.count };
      const service = await load(db.query, show.connection, box.open);
      const files = await xtreamEpisodes(service, { ...show, ref }, series).catch((cause) => {
        throw new Failure(502, "Could not load episodes", { cause });
      });
      if (!files.length) return { episodes: 0 };
      const upload = token();
      await db.query("INSERT INTO playlist_uploads(owner,token) VALUES($1,$2)", [user.id, upload]);
      try {
        await ingest(db, user.id, { files }, box.seal, upload, false, 4, show.connection, "xtream");
        await change(
          db,
          user.id,
          playlist,
          { revision: show.revision, upload, append: true },
          show.connection,
        );
        return { episodes: files.length };
      } finally {
        await db.query("DELETE FROM playlist_uploads WHERE token=$1", [upload]);
      }
    };
    if (!pending.has(key))
      pending.set(
        key,
        run().finally(() => pending.delete(key)),
      );
    return pending.get(key);
  });
  app.get("/api/admin/connections", async (req) => {
    await auth(req, true);
    return db.query(list + " FROM connections c ORDER BY c.id");
  });
  app.get("/api/connections", async (req) => {
    const user = await scoped(req);
    return {
      items: await db.query(
        'SELECT c.id,c.identity AS "connectionRef",c.addon_disabled AS "addonDisabled",x.addon_hidden AS "addonHidden",c.label,c.kind,c.mode,c.all_profiles AS "allProfiles",c.revision,c.owner IS NOT NULL AS personal,c.parts,c.provider_progress AS "providerProgress",c.hours,c.guide_hours AS "guideHours",c.refresh_schedule AS schedule,c.guide_schedule AS "guideSchedule",c.refreshed,c.guided,c.capacity,x.enabled,c.last_error AS error FROM connections c JOIN profile_connections x ON x.connection=c.id WHERE x.profile=$1 ORDER BY c.id',
        [user.id],
      ),
    };
  });
  for (const admin of [true, false]) {
    const base = admin ? "/api/admin/connections" : "/api/connections";
    registerPlex(app, base, admin ? auth : scoped, admin, box, request);
    for (const edit of [false, true])
      app.route({
        method: edit ? "PUT" : "POST",
        url: base + (edit ? "/:id" : ""),
        bodyLimit: 524288,
        handler: async (req) => {
          const user = admin ? await auth(req, true) : await scoped(req);
          const parsed = connection
            .extend({ plexSelection: z.string().min(1).max(8192).optional() })
            .safeParse(req.body);
          if (!parsed.success)
            throw new Failure(400, "Check the name, address and routing options");
          const v = parsed.data;
          if (
            !admin &&
            (!user.canImport ||
              v.lan ||
              v.expose ||
              v.allProfiles ||
              v.profiles.length ||
              v.mode !== "full")
          )
            throw new Failure(403, "Profile-only connections require full proxy");
          if (proxyOnly(v.kind) && v.mode !== "full")
            throw new Failure(400, "This provider requires Full proxy");
          if (v.mode !== "full" && !v.expose)
            throw new Failure(400, "Approve direct credential exposure first");
          const id = edit ? idOf(req.params) : null;
          if (v.plexSelection) {
            if (v.kind !== "plex" || v.endpoint)
              throw new Failure(400, "Choose one Plex sign-in method");
            v.endpoint = plexEndpoint(box, v.plexSelection, req, admin, user.id);
          }
          if ((v.kind === "jellyfin" || v.kind === "emby") && v.endpoint) {
            const input = v.endpoint;
            const issue = endpointProblem(v.kind, input, v.mode);
            if (issue) throw new Failure(400, issue);
            if (input.key)
              v.endpoint = { url: input.url, username: input.username, key: input.key };
            else {
              if (
                id &&
                !(
                  await db.query(
                    "SELECT id FROM connections WHERE id=$1 AND kind=$2 AND revision=$3 AND ($4 OR owner=$5)",
                    [id, v.kind, v.revision, admin, user.id],
                  )
                ).length
              )
                throw unavailable();
              try {
                providerAddress(input.url, { ...v, endpoint: input });
                v.endpoint = await mediaLogin(request, {
                  kind: v.kind,
                  lan: v.lan,
                  endpoint: input,
                });
              } catch {
                throw new Failure(
                  400,
                  "Could not sign in. Check the server address, username, password and network access.",
                );
              }
              const fresh = admin ? await auth(req, true) : await scoped(req);
              if (fresh.id !== user.id || (!admin && !fresh.canImport)) throw unavailable();
            }
          }
          return db.transaction(async (q) => {
            await lockAssignments(q);
            const [old] = id
              ? await q<Stored>(
                  "SELECT * FROM connections WHERE id=$1 AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE",
                  [id],
                )
              : [];
            if (id && (!old || (!admin && old.owner !== user.id))) throw unavailable();
            if (old && (v.revision !== old.revision || v.kind !== old.kind))
              throw new Failure(409, "Reload connection before editing");
            const data = v.endpoint ?? (old ? decrypt(old.secret, box.open) : undefined);
            if (!data) throw new Failure(400, "Enter a provider address");
            const problem = endpointProblem(v.kind, data, v.mode);
            if (problem) throw new Failure(400, problem);
            try {
              if (v.kind === "smb") {
                if (!admin || !v.lan) throw Error("Server LAN approval required");
              } else providerAddress(data.url, { ...v, endpoint: data });
              if (data.playlist) providerAddress(data.playlist, { ...v, endpoint: data });
              if (data.guide) providerAddress(data.guide, { ...v, endpoint: data });
            } catch {
              throw new Failure(
                400,
                "Check the provider and guide addresses. SMB requires administrator LAN approval.",
              );
            }
            const owner = old?.owner ?? (admin ? null : user.id);
            if (v.allProfiles && owner !== null)
              throw new Failure(400, "Profile-only connections cannot be shared");
            if (
              v.providerProgress &&
              (owner === null || !["jellyfin", "emby", "plex"].includes(v.kind))
            )
              throw new Failure(400, "Progress sharing requires a profile-only media server");
            const selected = owner !== null ? [owner] : Array.from(new Set(v.profiles));
            const profiles = (
              await q<{ id: number }>(
                "SELECT id FROM profiles WHERE $1 OR id=ANY($2::int[]) ORDER BY id",
                [v.allProfiles, selected],
              )
            ).map((row) => row.id);
            if (!v.allProfiles && profiles.length !== selected.length)
              throw new Failure(400, "Unknown profile");
            const plan = isIndexed(v.kind) && v.hours ? v.schedule : null;
            const guidePlan =
              (data.guide || v.kind === "xtream") && v.guideHours ? v.guideSchedule : null;
            const args = [
              v.label,
              v.kind,
              box.seal(JSON.stringify(data)),
              v.mode,
              v.mode !== "full" && v.expose,
              v.lan,
              v.kind === "stalker" ? 1 : isMetadata(v.kind) ? null : v.capacity,
              owner,
              isIndexed(v.kind) ? v.hours : 0,
              data.guide || v.kind === "xtream" ? v.guideHours : 0,
              v.allProfiles,
              ["xtream", "m3u"].includes(v.kind) ? v.parts : 15,
              v.providerProgress,
              plan ? JSON.stringify(plan) : null,
              guidePlan ? JSON.stringify(guidePlan) : null,
              scheduledAt(plan),
              scheduledAt(guidePlan),
            ];
            const [saved] = await q<{ id: number; revision: number }>(
              id
                ? "UPDATE connections SET label=$1,kind=$2,secret=$3,mode=$4,expose=$5,lan=$6,capacity=$7,owner=$8,hours=$9,guide_hours=$10,all_profiles=$11,parts=$12,provider_progress=$13,refresh_schedule=$14::jsonb,guide_schedule=$15::jsonb,refresh_due=$16,guide_due=$17,revision=revision+1,refreshed=null,guided=null,lease=null,last_error=null WHERE id=$18 RETURNING id,revision"
                : "INSERT INTO connections(label,kind,secret,mode,expose,lan,capacity,owner,hours,guide_hours,all_profiles,parts,provider_progress,refresh_schedule,guide_schedule,refresh_due,guide_due) VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14::jsonb,$15::jsonb,$16,$17) RETURNING id,revision",
              id ? [...args, id] : args,
            );
            if (!saved) throw unavailable();
            if (v.kind === "addon" && v.addonDisabled)
              await q("UPDATE connections SET addon_disabled=$2::jsonb WHERE id=$1", [
                saved.id,
                JSON.stringify(v.addonDisabled),
              ]);
            await q("DELETE FROM playbacks WHERE connection=$1", [saved.id]);
            await detach(
              q,
              saved.id,
              v.mode === "direct" || (old && old.parts !== args[11]) ? [] : profiles,
            );
            await q("UPDATE playlists SET name=$2 WHERE connection=$1", [saved.id, v.label]);
            await q(
              "DELETE FROM profile_connections WHERE connection=$1 AND NOT(profile=ANY($2::int[]))",
              [saved.id, profiles],
            );
            await q(
              "INSERT INTO profile_connections(profile,connection) SELECT unnest($1::int[]), $2 ON CONFLICT DO NOTHING",
              [profiles, saved.id],
            );
            await updateVisibility(q, saved.id);
            await audit(q, user.userId ?? user.id, "connection_changed", saved.id);
            return saved;
          });
        },
      });
    app.post(base + "/:id/test", async (req) => {
      const user = admin ? await auth(req, true) : await scoped(req),
        id = idOf(req.params);
      if (
        !admin &&
        !(
          await db.query("SELECT 1 FROM profile_connections WHERE connection=$1 AND profile=$2", [
            id,
            user.id,
          ])
        ).length
      )
        throw unavailable();
      const service = await load(db.query, id, box.open);
      try {
        const signal = AbortSignal.timeout(20000);
        if (service.kind === "smb") await Array.fromAsync(shareFiles(service, true, signal));
        else if (service.kind === "stalker") await portalSession(service, signal);
        else if (cloudFiles(service.kind)) await cloud(service, request, signal).test();
        else if (isMetadata(service.kind)) await testMetadata(service, request, signal);
        else await testFeed(service, signal);
        return { reachable: true };
      } catch (error) {
        const detail = service.kind === "xtream" && xtreamProblem(error);
        if (detail) throw new Failure(502, detail, { cause: error });
        throw new Failure(
          502,
          service.kind === "stalker"
            ? "Portal verification failed. Check the endpoint, server registration and provider access."
            : "Provider check failed. Check the address, credentials and server network access.",
          { cause: error },
        );
      }
    });
  }
  app.put("/api/connections/:id/enabled", async (req) => {
    const user = await scoped(req),
      id = idOf(req.params);
    if (!user.canEdit) throw new Failure(403, "Profile settings are locked");
    const parsed = z.object({ enabled: z.boolean() }).safeParse(req.body);
    if (!parsed.success) throw new Failure(400, "Choose visibility");
    return db.transaction(async (q) => {
      if (
        !(
          await q(
            "UPDATE profile_connections SET enabled=$3 WHERE profile=$1 AND connection=$2 RETURNING 1",
            [user.id, id, parsed.data.enabled],
          )
        ).length
      )
        throw unavailable();
      await updateVisibility(q, id);
      if (!parsed.data.enabled)
        await q(
          "DELETE FROM playbacks WHERE connection=$1 AND device IN(SELECT id FROM sessions WHERE profile=$2)",
          [id, user.id],
        );
      return parsed.data;
    });
  });
  app.post(
    "/api/admin/connections/:id/reveal",
    { config: { rateLimit: { max: 5, timeWindow: "1 minute" } } },
    async (req) => {
      const actor = await auth(req, true),
        id = idOf(req.params);
      const [owner] = await db.query<{ password: string }>(
        "SELECT password FROM accounts WHERE id=$1 AND admin",
        [actor.id],
      );
      const data = z.object({ password: z.string().max(256) }).safeParse(req.body);
      if (!data.success || !owner || !(await matches(data.data.password, owner.password)))
        throw new Failure(403, "Confirm administrator password");
      const service = await load(db.query, id, box.open);
      await audit(db.query, actor.id, "connection_reveal", id);
      return service.endpoint;
    },
  );
  app.post("/api/connections/:id/refresh", async (req) => {
    const user = await scoped(req),
      id = idOf(req.params);
    if (
      !user.canImport ||
      !(await db.query("SELECT 1 FROM connections WHERE id=$1 AND owner=$2", [id, user.id])).length
    )
      throw unavailable();
    return refreshConnection(db, box, id, true, request);
  });
  app.post("/api/admin/connections/:id/refresh", async (req) => {
    await auth(req, true);
    return refreshConnection(db, box, idOf(req.params), true, request);
  });
  for (const admin of [true, false]) {
    app.delete((admin ? "/api/admin/connections/" : "/api/connections/") + ":id", async (req) => {
      const actor = admin ? await auth(req, true) : await scoped(req);
      const id = idOf(req.params);
      if (!admin && !actor.canImport) throw unavailable();
      const { revision } = parseRevision(req.query);
      return db.transaction(async (q) => {
        const [row] = await q<{ owner: number | null }>(
          "SELECT owner FROM connections WHERE id=$1 AND revision=$2 AND (lease IS NULL OR lease<now() OR last_error IS NOT NULL) FOR UPDATE",
          [id, revision],
        );
        if (!row || (!admin && row.owner !== actor.id)) throw unavailable();
        await q("DELETE FROM playbacks WHERE connection=$1", [id]);
        await detach(q, id, []);
        await q("DELETE FROM connections WHERE id=$1", [id]);
        await audit(q, actor.userId ?? actor.id, "connection_removed", id);
        return { removed: true };
      });
    });
  }
  function logRefresh(error: unknown) {
    if (error instanceof Failure && error.statusCode < 500) return;
    console.error(JSON.stringify({ event: "refresh_failed", ...describeError(error) }));
  }
  async function schedule() {
    const rows = await db.query<{
      id: number;
    }>(`SELECT id FROM connections WHERE mode<>'direct' AND kind IN ('m3u','xtream','stalker','jellyfin','emby','plex','webdav','smb','debrid','alldebrid','premiumize','torbox')
 AND EXISTS(SELECT 1 FROM profile_connections WHERE connection=connections.id)
 AND (lease IS NULL OR lease<now()) AND ((hours>0 AND COALESCE(refresh_due,refreshed+hours*interval '1 hour','-infinity')<=now())
 OR (guide_hours>0 AND COALESCE(guide_due,guided+guide_hours*interval '1 hour','-infinity')<=now())
 OR (all_profiles AND (refreshed IS NOT NULL OR hours>0 OR guide_hours>0) AND EXISTS(
   SELECT 1 FROM profile_connections x WHERE x.connection=connections.id AND NOT EXISTS(
     SELECT 1 FROM playlists p WHERE p.owner=x.profile AND p.connection=x.connection
   )
 ))) ORDER BY id`);
    for (const row of rows)
      await refreshConnection(db, box, row.id, false, request).catch(logRefresh);
  }
  const timer = setInterval(() => schedule().catch(logRefresh), 60000);
  timer.unref();
  app.addHook("onReady", async () => {
    void schedule().catch(logRefresh);
  });
  app.addHook("onClose", async () => clearInterval(timer));
}

function parseRevision(value: unknown) {
  const revision = z.object({ revision: z.coerce.number().int().positive() }).safeParse(value);
  if (!revision.success) throw new Failure(400, "Review the connection before deleting it");
  return revision.data;
}
// Managed media fingerprints include the connection id. Remove only orphaned rows.
async function detach(q: Query, id: number, keep: number[]) {
  const removed = await q<{ id: number }>(
    "SELECT id FROM playlists WHERE connection=$1 AND NOT(owner=ANY($2::int[])) FOR UPDATE",
    [id, keep],
  );
  if (!removed.length) return;
  const ids = removed.map((row) => row.id);
  const old = await q<{ media: number }>(
    "SELECT i.media FROM playlist_items i JOIN media m ON m.id=i.media WHERE i.playlist=ANY($1::int[]) AND (m.favorite OR m.seconds>0 OR m.completed OR m.live_watched IS NOT NULL) FOR UPDATE OF m",
    [ids],
  );
  await retainActivity(
    q,
    old.map((r) => r.media),
  );
  await q(
    `DELETE FROM media m WHERE m.id IN(SELECT media FROM playlist_items WHERE playlist=ANY($1::int[]))
    AND NOT EXISTS(SELECT 1 FROM playlist_items i WHERE i.media=m.id AND NOT(i.playlist=ANY($1::int[])))`,
    [ids],
  );
  await q("DELETE FROM playlists WHERE id=ANY($1::int[])", [ids]);
}
async function updateVisibility(q: Query, id: number) {
  await q(
    "UPDATE playlists p SET enabled=x.enabled FROM profile_connections x WHERE p.connection=$1 AND x.connection=p.connection AND x.profile=p.owner",
    [id],
  );
  await q(
    `UPDATE media m SET visible=EXISTS(SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist WHERE i.media=m.id AND p.enabled)
 WHERE m.id IN (SELECT i.media FROM playlist_items i JOIN playlists p ON p.id=i.playlist WHERE p.connection=$1)`,
    [id],
  );
}
