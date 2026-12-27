import type { FastifyInstance, FastifyReply, FastifyRequest } from "fastify";
import { validOrigin } from "../core/addons.ts";
import { cloudFiles } from "../core/connections.ts";
import type { Account, Source } from "../core/media.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database, Query } from "../packages/database/index.ts";
import { portalReference } from "../packages/iptv/m3u.ts";
import { cloud, cloudPrefix } from "../packages/providers/cloud.ts";
import { portalSession } from "../packages/providers/stalker.ts";
import type { ProviderJson } from "../packages/providers/transport.ts";
import { decrypt } from "./connections.ts";
import { episodes } from "./episodes.ts";
import { Failure } from "./failure.ts";
import { replayZone } from "./guide.ts";
import { directService, selection } from "./managed-streams.ts";
import type { Relay } from "./relay.ts";
import { digest } from "./security.ts";
import { session } from "./sessions.ts";

const params = contract.schema(contract.id);
const itemId = (req: FastifyRequest) => contract.id.parse(req.params).id;
// Capture uses the same visible live membership as tuning.
const liveChannel = `m.visible AND m.kind='live' AND EXISTS (
  SELECT 1 FROM active_items i JOIN playlists l ON l.id=i.playlist
  WHERE l.owner=m.owner AND l.enabled AND i.media=m.id AND i.kind='live')`;
const deadline = "statement_timestamp() + interval '45 seconds'";

type DeviceRow = {
  id: number;
  current?: boolean;
  name: string | null;
  activePlaybacks: number;
  lastPlaybackId: number | null;
  signOutReview?: string;
};

export async function listDevices(query: Query, account: number, access?: string) {
  const rows = await query<DeviceRow>(
    `SELECT s.id,s.device,s.name,s.started,s.expires,s.client,s.reported,s.reminder,${access ? "s.digest=$2 AND s.access_expires>statement_timestamp() AS current," : ""}
     count(p.id)::int AS "activePlaybacks",max(p.id) AS "lastPlaybackId"
     FROM sessions s LEFT JOIN playbacks p ON p.device=s.id AND NOT p.paused AND p.expires>statement_timestamp()
     WHERE s.account=$1 AND s.expires>statement_timestamp()
     GROUP BY s.id,s.client,s.reported,s.reminder,s.device,s.name,s.started,s.expires,s.digest,s.access_expires
     ORDER BY s.started DESC,s.id DESC`,
    access ? [account, access] : [account],
  );
  if (access) {
    const self = rows.find((row) => row.current);
    if (!self) throw new Failure(401, "Sign in to continue");
    if (rows.length > 1) {
      // IDs are stable across renewal. A replacement player always has a larger ID.
      const others = rows
        .filter((row) => !row.current)
        .map((row) => [row.id, row.name, row.activePlaybacks, row.lastPlaybackId]);
      self.signOutReview = digest(JSON.stringify([account, self.id, others]));
    }
  }
  return rows;
}

export async function signOutOthers(db: Database, account: number, access: string, review: string) {
  await db.transaction(async (q) => {
    // Use the sign-in and playback-start lock, then take a fresh snapshot after
    // any competing sign-in, rename, logout, player release or renewal commits.
    const [enabled] = await q("SELECT id FROM accounts WHERE id=$1 AND NOT disabled FOR UPDATE", [
      account,
    ]);
    if (!enabled) throw new Failure(401, "Sign in to continue");
    await q("SELECT id FROM sessions WHERE account=$1 ORDER BY id FOR UPDATE", [account]);
    await q(
      `SELECT p.id FROM playbacks p JOIN sessions s ON p.device=s.id
      WHERE s.account=$1 AND s.digest<>$2 ORDER BY p.id FOR UPDATE OF p`,
      [account, access],
    );
    const rows = await listDevices(q, account, access);
    if (rows.find((row) => row.current)?.signOutReview !== review)
      throw new Failure(409, "Devices changed. Review the list again.");
    const targets = rows.filter((row) => !row.current).map((row) => row.id);
    // Session foreign keys also remove pairing codes, refresh history and player slots.
    await q("DELETE FROM sessions WHERE account=$1 AND digest<>$2 AND id=ANY($3::int[])", [
      account,
      access,
      targets,
    ]);
  });
}

async function stopPlayers(
  db: Database,
  account: number,
  device: number,
  body: unknown,
  actor?: number,
) {
  const { activePlaybacks, lastPlaybackId } = contract.playbackActivity.parse(body);
  await db.transaction(async (q) => {
    const [target] = await q(
      `SELECT s.id FROM sessions s JOIN accounts a ON s.account=a.id
       WHERE s.id=$1 AND s.account=$2 AND s.expires>now() AND NOT a.disabled
       ${actor ? "AND NOT a.admin" : ""} FOR UPDATE OF s`,
      [device, account],
    );
    if (!target) throw new Failure(404, "Device unavailable");
    // A replacement always has a larger ID. Roll back the entire stop on a stale review.
    const [stopped] = await q<{ count: number; latest: number | null }>(
      `WITH removed AS (
         DELETE FROM playbacks WHERE device=$1 AND NOT paused AND expires>statement_timestamp() RETURNING id
       ) SELECT count(*)::int AS count,max(id) AS latest FROM removed`,
      [device],
    );
    if (stopped?.count !== activePlaybacks || stopped.latest !== lastPlaybackId)
      throw new Failure(409, "Playback changed. Reload devices before stopping playback.");
    if (actor)
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
        actor,
        JSON.stringify({ action: "playback_stopped", device, count: stopped.count }),
        account,
      ]);
  });
}

export function registerPlayback(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest, admin?: boolean) => Promise<Account>,
  open: (address: string) => string,
  relay: Relay,
  request: ProviderJson,
) {
  const activity = contract.schema(contract.playbackActivity);
  app.post(
    "/api/devices/:id/stop-playback",
    { schema: { params, body: activity } },
    async (req, reply) => {
      const user = await current(req);
      await stopPlayers(db, user.id, itemId(req), req.body);
      return reply.code(204).send();
    },
  );
  app.post(
    "/api/users/:id/devices/:device/stop-playback",
    {
      schema: { params: contract.schema(contract.memberDevice), body: activity },
    },
    async (req, reply) => {
      const actor = await current(req, true);
      const { id, device } = contract.memberDevice.parse(req.params);
      await stopPlayers(db, id, device, req.body, actor.id);
      return reply.code(204).send();
    },
  );

  app.post("/api/media/:id/playback", { schema: { params } }, (req, reply) => start(req, reply));
  app.post(
    "/api/media/:id/replay",
    { schema: { params, body: contract.schema(contract.replay) } },
    (req, reply) => start(req, reply, contract.replay.parse(req.body)),
  );

  app.post(
    "/api/media/:id/episode-playback",
    { schema: { params, body: contract.schema(contract.episodeStart) } },
    (req, reply) => start(req, reply, undefined, contract.episodeStart.parse(req.body)),
  );

  app.get("/api/media/:id/capture", { schema: { params } }, async (req) => {
    const user = await current(req);
    const [row] = await db.query(
      `SELECT 1 FROM media m JOIN accounts a ON a.id=$3
       WHERE m.id=$1 AND m.owner=$2 AND NOT a.disabled AND ${liveChannel}`,
      [itemId(req), user.id, user.userId],
    );
    return { allowed: Boolean(row) };
  });

  for (const purpose of ["capture", "recording-playback"] as const) {
    app.post(`/api/media/:id/${purpose}`, { schema: { params } }, (req, reply) =>
      start(req, reply, undefined, undefined, purpose),
    );
  }

  // Older Android builds ask for this before opening Home. No rule is stored or enforced.
  app.get("/api/addons", async (req) => {
    await current(req);
    return { revision: 1, personal: true, rules: [] };
  });

  // Local and SMB files have no web origin. Keep paths and share names on device.
  app.post(
    "/api/folders/playback",
    { schema: { body: { type: "object", additionalProperties: false } } },
    async (req, reply) => {
      const { id } = await current(req);
      const slot = await db.transaction(async (q) => {
        const { account, device } = await lockPlayer(q, id, session(req));
        await checkCapacity(q, account.id, account.playback_limit);
        return reserve(q, id, device.id, null, null, null, false);
      });
      return reply.code(201).send({ playbackId: slot.id });
    },
  );

  // Android contacts providers directly. Only public origins enter this API.
  for (const kind of ["media-server", "addons"]) {
    const addon = kind === "addons";
    const body = addon ? contract.addonPlayback : contract.mediaServer;
    app.post(
      `/api/${kind}/playback`,
      { schema: { body: contract.schema(body) } },
      async (req, reply) => {
        const { id } = await current(req);
        const input = body.parse(req.body);
        if (!validOrigin(input.origin)) throw new Failure(400, "Expected an HTTP or HTTPS origin");
        const slot = await db.transaction(async (q) => {
          const { account, device } = await lockPlayer(q, id, session(req));
          if (addon) {
            const request = contract.addonPlayback.parse(req.body);
            if (!request.addons.every(validOrigin))
              throw new Failure(400, "Expected HTTP or HTTPS addon origins");
          }
          await checkCapacity(q, account.id, account.playback_limit);
          return reserve(
            q,
            id,
            device.id,
            null,
            digest(JSON.stringify([id, input.origin])),
            null,
            false,
            addon,
          );
        });
        return reply.code(201).send({ playbackId: slot.id });
      },
    );
  }

  app.post("/api/connections/:id/direct-playback", { schema: { params } }, async (req, reply) => {
    const user = await current(req);
    const result = await db.transaction(async (q) => {
      const { account, device } = await lockPlayer(q, user.id, session(req));
      const service = await directService(q, user.id, itemId(req), open, true);
      if (service.revision !== (req.body as { revision?: number } | null)?.revision)
        throw new Failure(409, "Reload connection");
      await checkCapacity(q, account.id, account.playback_limit);
      await connectionCapacity(q, service.id, service.capacity);
      const slot = await reserve(
        q,
        user.id,
        device.id,
        null,
        null,
        null,
        false,
        service.kind === "addon",
      );
      await q("UPDATE playbacks SET connection=$1 WHERE id=$2", [service.id, slot.id]);
      return { playbackId: slot.id };
    });
    return reply.code(201).send(result);
  });

  app.post("/api/connections/playback", async (req, reply) => {
    const user = await current(req);
    const result = await db.transaction(async (q) => {
      const { account, device } = await lockPlayer(q, user.id, session(req));
      const { provider, url } = await selection(q, user.id, req.body, open);
      await checkCapacity(q, account.id, account.playback_limit);
      await connectionCapacity(q, provider.id, provider.capacity);
      const slot = await reserve(q, user.id, device.id, null, null, null, false, true);
      await q("UPDATE playbacks SET connection=$1 WHERE id=$2", [provider.id, slot.id]);
      return {
        playbackId: slot.id,
        url: provider.mode === "full" ? relay(slot.id, provider, url) : url,
        ...(provider.mode !== "full" && provider.addonMedia
          ? { addonMedia: provider.addonMedia }
          : {}),
        ...(provider.mode !== "full" && url.startsWith("http://") ? { directHttp: true } : {}),
      };
    });
    return reply.code(201).send(result);
  });

  async function start(
    req: FastifyRequest,
    reply: FastifyReply,
    replay?: ReturnType<typeof contract.replay.parse>,
    episode?: ReturnType<typeof contract.episodeStart.parse>,
    purpose?: "capture" | "recording-playback",
  ) {
    const user = await current(req);
    const result = await db.transaction(async (q) => {
      const { account, device } = await lockPlayer(q, user.id, session(req));
      const [media] = await q<{
        address: string;
        seconds: number;
        revision: number;
        completed: boolean;
        connections: number | null;
        allowed: boolean;
        handle: string | null;
      }>(
        `SELECT m.address,m.seconds,m.revision,m.completed,(${liveChannel}) AS allowed,
         (SELECT l.handle FROM active_items i JOIN playlists l ON l.id=i.playlist
          WHERE i.media=m.id AND l.owner=m.owner AND l.enabled AND i.kind='live'
          ORDER BY l.quick DESC,l.id LIMIT 1) AS handle,
         (SELECT min(i.connections) FROM playlist_items i JOIN playlists l ON l.id=i.playlist
          WHERE i.media=m.id AND l.enabled) AS connections
         FROM media m JOIN accounts a ON a.id=$3 WHERE m.id=$1 AND m.owner=$2 AND m.visible`,
        [itemId(req), user.id, user.userId],
      );
      if (!media) throw new Failure(404, "Media not found");
      if (purpose && !media.allowed) throw new Failure(403, "Recording is unavailable");
      const navigation = episode ? await episodes(q, user.id, itemId(req), episode) : undefined;
      const zone = replay ? await replayZone(q, user.id, itemId(req), replay) : undefined;
      await checkCapacity(q, account.id, account.playback_limit);
      // A local recording consumes an account slot but opens no provider connection.
      if (purpose === "recording-playback") {
        const [slot] = await q<{ id: number }>(
          `INSERT INTO playbacks(device,expires,media,capture) VALUES($1,${deadline},$2,true) RETURNING id`,
          [device.id, itemId(req)],
        );
        if (!slot) throw Error("Missing playback reservation");
        return { playbackId: slot.id };
      }
      // Count all sessions and media types, including replay. Keep the scope on
      // the reservation even if its playlist is refreshed during playback.
      const raw = open(media.address);
      const { url: address, formats }: Pick<Source, "url" | "formats"> = raw.startsWith("{")
        ? JSON.parse(raw)
        : { url: raw };
      const portal = portalReference.test(address);
      const input = purpose === "capture" ? (formats?.m3u8 ?? address) : address;
      const provider = digest(
        JSON.stringify([user.id, portal ? "portal" : new URL(address).origin]),
      );
      const connections = portal ? 1 : media.connections;
      const [service] = await q<{
        id: number;
        mode: string;
        capacity: number | null;
        kind: string;
        identity: string;
        secret: string;
        lan: boolean;
        expose: boolean;
        enabled: boolean;
      }>(
        `SELECT c.id,c.mode,c.capacity,c.kind,c.identity,c.secret,c.lan,c.expose,coalesce(x.enabled,false) AS enabled FROM playlist_items i JOIN playlists p ON p.id=i.playlist
        JOIN connections c ON c.id=p.connection LEFT JOIN profile_connections x ON x.profile=p.owner AND x.connection=c.id
        WHERE i.media=$1 AND p.owner=$2 ORDER BY p.id LIMIT 1 FOR UPDATE OF c`,
        [itemId(req), user.id],
      );
      if (address.startsWith(cloudPrefix) !== !!(service && cloudFiles(service.kind)))
        throw new Failure(422, "Unsupported cloud source");
      if (service) {
        if (!service.enabled || (service.mode !== "full" && !service.expose))
          throw new Failure(403, "Connection unavailable");
        await connectionCapacity(q, service.id, service.capacity, connections);
      }
      const lease = await reserve(
        q,
        user.id,
        device.id,
        replay ? null : itemId(req),
        provider,
        connections,
        !!purpose,
      );
      if (service) {
        await q("UPDATE playbacks SET connection=$1 WHERE id=$2", [service.id, lease.id]);
        if (service.kind === "stalker" || cloudFiles(service.kind)) {
          if (service.kind === "stalker" && (!portal || service.mode !== "full"))
            throw new Failure(422, "Unsupported portal source");
          return {
            playbackId: lease.id,
            registration: {
              proxy: service.mode === "full",
              provider: {
                kind: service.kind,
                lan: service.lan,
                endpoint: decrypt(service.secret, open),
              },
              identity: service.identity,
              address,
            },
            seconds: media.seconds,
            revision: media.revision,
            watched: media.completed,
          };
        }
        if (service.mode === "full") {
          if (portal)
            throw new Failure(422, "This playback type is unavailable through this connection");
          const endpoint = decrypt(service.secret, open);
          const wrap = (v: string) =>
            relay(lease.id, { kind: service.kind, lan: service.lan, endpoint }, v);
          if (zone && replay) {
            const target = new URL(address);
            const route = /^\/live\/([^/]+\/[^/]+)\/(\d+\.(?:ts|m3u8))$/.exec(target.pathname);
            if (!route || target.search) throw new Failure(422, "Unsupported replay address");
            const date = new Intl.DateTimeFormat("en-GB", {
              timeZone: zone,
              year: "numeric",
              month: "2-digit",
              day: "2-digit",
              hour: "2-digit",
              minute: "2-digit",
              hourCycle: "h23",
            });
            const fields = Object.fromEntries(
              date.formatToParts(replay.start * 1000).map((p) => [p.type, p.value]),
            );
            const minutes = Math.ceil(replay.stop / 60) - Math.floor(replay.start / 60);
            const time =
              fields.year +
              "-" +
              fields.month +
              "-" +
              fields.day +
              ":" +
              fields.hour +
              "-" +
              fields.minute;
            target.pathname =
              "/timeshift/" + route[1] + "/" + minutes + "/" + time + "/" + route[2];
            return { playbackId: lease.id, url: wrap(target.href) };
          }
          return {
            playbackId: lease.id,
            url: wrap(input),
            seconds: media.seconds,
            revision: media.revision,
            watched: media.completed,
            navigation,
            ...(media.allowed ? { recordable: true } : {}),
            ...(formats
              ? {
                  formats: Object.fromEntries(
                    Object.entries(formats).map(([k, v]) => [
                      k,
                      typeof v === "string" ? wrap(v) : v,
                    ]),
                  ),
                }
              : {}),
          };
        }
        if (["jellyfin", "emby", "plex"].includes(service.kind)) {
          const endpoint = decrypt(service.secret, open);
          const target = new URL(address);
          if (target.origin !== new URL(endpoint.url).origin)
            throw new Failure(422, "Use Full proxy for this endpoint");
          if (endpoint.key)
            target.searchParams.set(
              service.kind === "plex" ? "X-Plex-Token" : "api_key",
              endpoint.key,
            );
          return {
            playbackId: lease.id,
            url: target.href,
            ...(target.protocol === "http:" ? { directHttp: true } : {}),
            seconds: media.seconds,
            revision: media.revision,
            watched: media.completed,
            navigation,
          };
        }
      }
      if (zone) return { playbackId: lease.id, liveUrl: address, zone };
      let source: { url: string } | { portal: string; handle: string } = { url: input };
      if (portalReference.test(address)) {
        const [membership] = await q<{ handle: string }>(
          `SELECT p.handle FROM playlists p JOIN active_items i ON i.playlist=p.id
          WHERE p.owner=$1 AND p.enabled AND i.media=$2 AND i.kind='live' ORDER BY p.id LIMIT 1`,
          [user.id, itemId(req)],
        );
        if (!membership) throw new Failure(404, "Channel unavailable");
        source = { portal: address, handle: membership.handle };
      }
      return {
        playbackId: lease.id,
        ...source,
        ...(service && input.startsWith("http://") ? { directHttp: true } : {}),
        ...(formats ? { formats } : {}),
        ...(media.handle && !portal && !purpose && !episode ? { liveHandle: media.handle } : {}),
        ...(media.allowed ? { recordable: true } : {}),
        ...(connections ? { connections } : {}),
        seconds: media.seconds,
        revision: media.revision,
        watched: media.completed,
        navigation,
      };
    });
    // Reserve capacity first, then contact the provider without holding database locks.
    if ("registration" in result && result.registration) {
      const { registration, playbackId, seconds, revision, watched } = result;
      const { provider, identity, address } = registration;
      try {
        const signal = AbortSignal.timeout(30000);
        const target = cloudFiles(provider.kind)
          ? await cloud(provider, request, signal).resolve(address)
          : await (await portalSession(provider, signal)).resolve(address, identity);
        const live = await db.query("SELECT 1 FROM playbacks WHERE id=$1 AND expires>now()", [
          playbackId,
        ]);
        if (!live.length) throw new Failure(409, "Playback authorization expired");
        // The signed file is self-contained. Never forward provider API credentials to media hosts.
        const url = registration.proxy
          ? relay(playbackId, { ...provider, endpoint: { url: provider.endpoint.url } }, target)
          : target;
        return reply.code(201).send({
          playbackId,
          url,
          seconds,
          revision,
          watched,
          ...(provider.kind === "stalker" ? { connections: 1, recordable: true } : {}),
        });
      } catch (error) {
        await db.query("DELETE FROM playbacks WHERE id=$1", [playbackId]);
        if (error instanceof Failure) throw error;
        throw new Failure(
          502,
          provider.kind === "stalker"
            ? "The portal could not open this channel"
            : "Cloud file unavailable. Refresh the connection and try again.",
          { cause: error },
        );
      }
    }
    return reply.code(201).send(result);
  }

  app.post("/api/playback/:id/started", { schema: { params } }, async (req, reply) => {
    const { id } = await current(req);
    await db.transaction(async (q) => {
      // Serialize starts and clears per account. A retry must never undo a clear.
      await q("SELECT id FROM profiles WHERE id=$1 FOR UPDATE", [id]);
      const [slot] = await q<{ media: number; reported: boolean }>(
        `SELECT p.media,p.reported FROM playbacks p JOIN sessions s ON s.id=p.device
         WHERE p.id=$1 AND s.digest=$2 AND s.profile=$3 AND p.expires>statement_timestamp()
         AND s.expires>statement_timestamp() AND s.access_expires>statement_timestamp()
         AND EXISTS (SELECT 1 FROM active_items i JOIN playlists l ON l.id=i.playlist
           WHERE i.media=p.media AND i.kind='live' AND l.owner=$3 AND l.enabled)
         FOR UPDATE OF p`,
        [itemId(req), session(req), id],
      );
      if (!slot) throw new Failure(404, "Live playback unavailable");
      if (slot.reported) return;
      await q(
        `UPDATE media SET live_watched=(
          SELECT coalesce(max(live_watched),0)+1 FROM media WHERE owner=$1 AND live_watched IS NOT NULL
        ) WHERE owner=$1 AND id=$2 AND visible`,
        [id, slot.media],
      );
      await q("UPDATE playbacks SET reported=true WHERE id=$1", [itemId(req)]);
    });
    return reply.code(204).send();
  });

  app.delete("/api/live-history", async (req, reply) => {
    const { id } = await current(req);
    await db.transaction(async (q) => {
      await q("SELECT id FROM profiles WHERE id=$1 FOR UPDATE", [id]);
      await q("UPDATE retained_activity SET live_watched=NULL WHERE owner=$1", [id]);
      await q("UPDATE media SET live_watched=NULL WHERE owner=$1 AND live_watched IS NOT NULL", [
        id,
      ]);
    });
    return reply.code(204).send();
  });

  // Keep the relay identity while an idle player holds only buffered samples.
  // Resume uses the same account and provider locks as a new start.
  for (const action of ["pause", "resume"]) {
    app.post(`/api/playback/:id/${action}`, { schema: { params } }, async (req, reply) => {
      const user = await current(req);
      await db.transaction(async (q) => {
        const { account, device } = await lockPlayer(q, user.id, session(req));
        const [slot] = await q<{
          paused: boolean;
          connection: number | null;
          provider_key: string | null;
          connections: number | null;
        }>(
          `SELECT p.paused,p.connection,p.provider_key,p.connections FROM playbacks p
           WHERE p.id=$1 AND p.device=$2 AND p.expires>statement_timestamp() AND NOT p.capture
           AND (p.media IS NULL OR EXISTS (SELECT 1 FROM media m WHERE m.owner=$3 AND m.id=p.media AND m.visible))
           FOR UPDATE`,
          [itemId(req), device.id, user.id],
        );
        if (!slot) throw new Failure(404, "Playback stopped or expired");
        const pause = action === "pause";
        if (slot.paused === pause) return;
        if (!pause) {
          await checkCapacity(q, account.id, account.playback_limit);
          if (slot.connection !== null) {
            const [service] = await q<{ capacity: number | null }>(
              `SELECT c.capacity FROM connections c JOIN profile_connections x ON x.connection=c.id
               WHERE c.id=$1 AND x.profile=$2 AND x.enabled AND (c.mode='full' OR c.expose) FOR UPDATE OF c,x`,
              [slot.connection, user.id],
            );
            if (!service) throw new Failure(403, "Connection unavailable");
            await connectionCapacity(q, slot.connection, service.capacity, slot.connections);
          }
          await checkProvider(q, user.id, slot.provider_key, slot.connections);
        }
        const updated = await q(
          `UPDATE playbacks SET paused=$2,expires=${deadline}
            WHERE id=$1 AND expires>statement_timestamp() RETURNING id`,
          [itemId(req), pause],
        );
        if (!updated.length) throw new Failure(404, "Playback expired");
      });
      return reply.code(204).send();
    });
  }

  // Refresh rotates the digest but keeps the device ID. Never revive an expired slot.
  app.put("/api/playback/:id", { schema: { params } }, async (req, reply) => {
    await current(req);
    const updated = await db.query(
      `UPDATE playbacks p SET expires=${deadline} FROM sessions s
       WHERE p.id=$1 AND p.device=s.id AND s.digest=$2 AND p.expires>statement_timestamp()
       AND s.expires>statement_timestamp() AND s.access_expires>statement_timestamp()
       AND (NOT p.capture OR EXISTS (SELECT 1 FROM media m JOIN accounts a ON a.id=s.account
            WHERE m.id=p.media AND m.owner=s.profile AND ${liveChannel})) RETURNING p.id`,
      [itemId(req), session(req)],
    );
    if (!updated.length)
      throw new Failure(404, "Playback stopped or expired. Reopen this title to continue.");
    return reply.code(204).send();
  });
  app.delete("/api/playback/:id", { schema: { params } }, async (req, reply) => {
    await current(req);
    await db.query(
      "DELETE FROM playbacks p USING sessions s WHERE p.id=$1 AND p.device=s.id AND s.digest=$2",
      [itemId(req), session(req)],
    );
    return reply.code(204).send();
  });
}

async function lockPlayer(q: Query, owner: number, access: string) {
  // Count in a fresh statement after competing starts and policy edits commit.
  const [account] = await q<{ id: number; playback_limit: number | null }>(
    "SELECT id,playback_limit FROM accounts WHERE id=(SELECT account FROM sessions WHERE profile=$1 AND digest=$2) AND NOT disabled FOR UPDATE",
    [owner, access],
  );
  const [device] = await q<{ id: number }>(
    `SELECT id FROM sessions WHERE profile=$1 AND digest=$2
         AND expires>statement_timestamp() AND access_expires>statement_timestamp() FOR SHARE`,
    [owner, access],
  );
  if (!account || !device) throw new Failure(401, "Sign in to continue");
  return { account, device };
}

async function checkCapacity(q: Query, owner: number, limit: number | null) {
  await q("DELETE FROM playbacks WHERE expires<=statement_timestamp()");
  if (limit !== null) {
    const [count] = await q<{ total: number }>(
      `SELECT count(*)::int AS total FROM playbacks p JOIN sessions s ON p.device=s.id
           WHERE s.account=$1 AND NOT p.paused AND s.expires>statement_timestamp() AND p.expires>statement_timestamp()`,
      [owner],
    );
    if (!count || count.total >= limit)
      throw new Failure(409, "Playback limit reached. Pause another player and try again.");
  }
}

async function reserve(
  q: Query,
  owner: number,
  device: number,
  media: number | null,
  provider: string | null,
  connections: number | null,
  capture: boolean,
  addon = false,
) {
  await checkProvider(q, owner, provider, connections);
  const [lease] = await q<{ id: number }>(
    `INSERT INTO playbacks(device,expires,media,provider_key,connections,capture,addon)
         VALUES($1,${deadline},$2,$3,$4,$5,$6) RETURNING id`,
    [device, media, provider, connections, capture, addon],
  );
  if (!lease) throw Error("Missing playback reservation");
  return lease;
}

async function checkProvider(
  q: Query,
  owner: number,
  provider: string | null,
  connections: number | null,
) {
  const [usage] = await q<{ total: number; cap: number | null }>(
    `SELECT count(*)::int AS total, min(p.connections) AS cap
         FROM playbacks p JOIN sessions s ON p.device=s.id
         WHERE s.profile=$1 AND s.expires>statement_timestamp() AND p.expires>statement_timestamp()
         AND NOT p.paused AND p.provider_key=$2`,
    [owner, provider],
  );
  if (!usage || usage.total >= Math.min(connections ?? Infinity, usage.cap ?? Infinity))
    throw new Failure(409, "Provider connection limit reached");
}

async function connectionCapacity(
  q: Query,
  id: number,
  capacity: number | null,
  limit?: number | null,
) {
  const [count] = await q<{ total: number }>(
    "SELECT count(*)::int AS total FROM playbacks WHERE connection=$1 AND NOT paused AND expires>now()",
    [id],
  );
  if (!count || count.total >= Math.min(capacity ?? Infinity, limit ?? Infinity))
    throw new Failure(409, "Provider connection limit reached");
}
