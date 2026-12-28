import { randomUUID } from "node:crypto";
import cookie from "@fastify/cookie";
import rateLimit from "@fastify/rate-limit";
import files from "@fastify/static";
import swagger from "@fastify/swagger";
import { Ajv } from "ajv";
import Fastify, { type FastifyReply, type FastifyRequest } from "fastify";
import type { Account } from "../core/media.ts";
import { compatibility, serverVersion } from "../core/releases.ts";
import { syncVersion } from "../core/sync.ts";
import * as contract from "../packages/api/contracts.ts";
import type { Database } from "../packages/database/index.ts";
import { PlaylistError } from "../packages/iptv/m3u.ts";
import { type ProviderJson, providerJson } from "../packages/providers/transport.ts";
import { accountPage } from "./accounts.ts";
import { accountFields, registerAppearance } from "./appearance.ts";
import { type AuditRow, auditEntry } from "./audit.ts";
import { registerBackups } from "./backups.ts";
import { channelGroupFilter, registerChannelGroups } from "./channel-groups.ts";
import { channelTitle, registerChannelLabels } from "./channel-labels.ts";
import { registerChannelLogos } from "./channel-logos.ts";
import { channelPosition, registerChannelOrder } from "./channel-order.ts";
import { incompatible, registerClientVersions } from "./client-versions.ts";
import { registerConnections } from "./connections.ts";
import { diagnostics, logError } from "./diagnostics.ts";
import { Failure } from "./failure.ts";
import {
  attachGuide,
  type GuideItem,
  guideGroups,
  programmeArtwork,
  searchChannels,
  searchGuide,
} from "./guide.ts";
import { registerHiddenChannels, shownChannels } from "./hidden-channels.ts";
import { home, ingest } from "./library.ts";
import { registerManagedStreams } from "./managed-streams.ts";
import { overviewReader } from "./overview.ts";
import { listDevices, registerPlayback, signOutOthers } from "./playback.ts";
import { limitedPlaylist, literalPattern, registerPlaylists } from "./playlists.ts";
import { audit, lockAssignments, profileInfo, provision, registerProfiles } from "./profiles.ts";
import { registerArt } from "./provider-art.ts";
import { reportProgress } from "./provider-progress.ts";
import { registerRelay } from "./relay.ts";
import { attemptBudget, digest, hash, matches, token, vault } from "./security.ts";
import { session, sessions } from "./sessions.ts";
import { sourceTracks } from "./source-tracks.ts";
import { registerSync } from "./sync.ts";
import { registerTemplates } from "./templates.ts";

class SessionRequired extends Failure {}
const authLimit = { rateLimit: { max: 10, timeWindow: "1 minute" } };
const body = (type: Parameters<typeof contract.schema>[0]) => ({ body: contract.schema(type) });
const params = contract.schema(contract.id);
const itemId = (req: FastifyRequest) => contract.id.parse(req.params).id;

export async function createApp(
  database: Database,
  options: {
    key: string;
    slowQueryMs?: number;
    code?: string;
    web?: string;
    home?: string;
    secure?: boolean;
    origin?: string;
    providerRequest?: ProviderJson;
  },
) {
  const publicUrl = options.origin ? new URL(options.origin) : undefined;
  function browserOrigin(host: string) {
    if (!publicUrl)
      return /^(localhost|127\.0\.0\.1)(:\d+)?$/.test(host) ? "http://" + host : undefined;
    if (host === publicUrl.host) return publicUrl.origin;
    if (publicUrl.protocol === "http:") {
      const port = publicUrl.port ? ":" + publicUrl.port : "";
      if (host === "localhost" + port || host === "127.0.0.1" + port) return "http://" + host;
    }
  }
  const app = Fastify({
    genReqId: () => randomUUID(),
    requestIdHeader: false,
    bodyLimit: 8192,
    requestTimeout: 120000,
  });
  const db = diagnostics(app, database, options.slowQueryMs);
  // Only URL components need coercion. In JSON, zero must never turn into null.
  const json = new Ajv();
  const url = new Ajv({ coerceTypes: true });
  app.setValidatorCompiler(({ schema, httpPart }) =>
    (httpPart === "params" || httpPart === "querystring" ? url : json).compile(schema),
  );
  const addresses = vault(options.key);
  await app.register(cookie);
  await app.register(rateLimit, { global: false });
  await app.register(swagger, {
    openapi: { info: { title: "Nuvora Server", version: serverVersion } },
  });
  app.addHook("onClose", () => db.close());
  app.addHook("onRequest", async (req, reply) => {
    reply
      .header("Cache-Control", "no-store")
      .header("Referrer-Policy", "no-referrer")
      .header("X-Content-Type-Options", "nosniff")
      .header(
        "Content-Security-Policy",
        "default-src 'self'; frame-ancestors 'none'; media-src http: https: blob:; connect-src 'self' http: https:; worker-src 'self' blob:; style-src 'self' 'unsafe-inline'; base-uri 'none'",
      );
    const route = req.routeOptions.url;
    if (
      route?.startsWith("/api/") &&
      !["/api/status", "/api/logout", "/api/refresh", "/api/devices/version"].includes(route) &&
      incompatible(req.headers)
    ) {
      return reply
        .header("X-Nuvora-Error", "CLIENT_UNSUPPORTED")
        .code(409)
        .send({
          code: "CLIENT_UNSUPPORTED",
          error: "This client is incompatible with this server.",
          ...compatibility,
        });
    }
    const origin = browserOrigin(req.host);
    if (!options.origin && !origin) throw new Failure(403, "Unexpected host");
    if (req.method !== "GET" && req.method !== "HEAD") {
      if (req.headers["x-nuvora"] !== "1" || (req.headers.origin && req.headers.origin !== origin))
        throw new Failure(403, "Invalid request origin");
    }
  });
  app.setErrorHandler((error: Error & { statusCode?: number }, req, reply) => {
    const status = error instanceof PlaylistError ? 422 : (error.statusCode ?? 500);
    const message =
      error instanceof Failure || error instanceof PlaylistError
        ? error.message
        : status === 429
          ? "Too many attempts. Try again in a minute."
          : status >= 500
            ? "Nuvora Server could not complete the request"
            : "Invalid request";
    if (error instanceof SessionRequired && req.cookies.nuvora_refresh)
      reply.header("X-Nuvora-Renew", "1");
    if (status >= 500) logError(req, status, reply.elapsedTime, error);
    reply.code(status).send({ error: message });
  });
  const loginAttempt = attemptBudget();
  const devices = sessions(db, options.secure ?? false);
  async function signedIn(access: string) {
    const [user] = await db.query<Account>(
      `SELECT a.${accountFields}
       FROM accounts a JOIN sessions s ON a.id=s.account
       WHERE s.digest=$1 AND s.expires>now() AND s.access_expires>now() AND NOT a.disabled`,
      [access],
    );
    if (!user) throw new SessionRequired(401, "Sign in to continue");
    return profileInfo(db, user, access);
  }
  async function current(req: FastifyRequest, admin = false) {
    const user = await signedIn(session(req));
    const expected = req.headers["x-nuvora-account"];
    if (expected && expected !== String(user.id))
      throw new Failure(401, "Account changed. Sign in again.");
    if (admin && !user.admin) throw new Failure(403, "Administrator access required");
    return user;
  }
  registerClientVersions(app, db, current);
  registerProfiles(app, db, current);
  async function scoped(req: FastifyRequest, admin = false) {
    const user = await current(req, admin);
    if (admin || req.url.startsWith("/api/devices/")) return user;
    const id = user.profileId;
    if (!id || (req.headers["x-nuvora-profile"] && req.headers["x-nuvora-profile"] !== String(id)))
      throw new Failure(403, "Choose a profile");
    return { ...user, userId: user.id, id };
  }
  async function editProfile(req: FastifyRequest) {
    const user = await scoped(req);
    if (req.method !== "GET" && !user.canEdit)
      throw new Failure(403, "Settings are managed by your administrator");
    return user;
  }
  const requestProvider = options.providerRequest ?? providerJson;
  registerManagedStreams(app, db.query, scoped, addresses, requestProvider);
  registerConnections(app, db, current, scoped, addresses, requestProvider);
  const relay = registerRelay(app, db, options.origin);
  const overview = overviewReader(db, options.home);
  registerSync(app, db, scoped, browserOrigin);
  registerBackups(app, db, current, options.key, options.home);
  app.get("/api/overview", async (req) => {
    await current(req, true);
    return overview();
  });
  app.get("/health", async () => {
    await db.query("SELECT 1");
    return { status: "ok" };
  });
  app.get("/api/openapi.json", { schema: { hide: true } }, async () => app.swagger());
  app.get("/api/status", async () => ({
    ...compatibility,
    setupRequired: !(await db.query("SELECT 1 FROM accounts WHERE admin")).length,
    codeRequired: !!options.code,
  }));
  app.post(
    "/api/setup",
    { schema: body(contract.setup), config: authLimit },
    async (req, reply) => {
      const { username, password, code } = contract.setup.parse(req.body);
      if (options.code && code !== options.code) throw new Failure(403, "Invalid setup code");
      const user = await db.transaction(async (q) => {
        const [user] = await q<Account>(
          `INSERT INTO accounts(username,password,admin) VALUES($1,$2,true) ON CONFLICT DO NOTHING RETURNING ${accountFields}`,
          [username.toLowerCase(), await hash(password)],
        );
        if (!user) throw new Failure(409, "Server already configured");
        await provision(q, user);
        return user;
      });
      return reply.code(201).send(user);
    },
  );
  app.post(
    "/api/login",
    { schema: body(contract.credentials), config: authLimit },
    async (req, reply) => {
      const { username, password } = contract.credentials.parse(req.body);
      const [user] = await db.query<{ id: number; password: string; disabled: boolean }>(
        "SELECT id,disabled,password FROM accounts WHERE username=$1",
        [username.toLowerCase()],
      );
      if (
        !(await loginAttempt(
          username.toLowerCase(),
          async () => (await matches(password, user?.password)) && !!user && !user.disabled,
        )) ||
        !user
      )
        throw new Failure(401, "Invalid username or password");
      return issue(req, reply, user);
    },
  );
  async function issue(
    req: FastifyRequest,
    reply: FastifyReply,
    user: { id: number; password: string },
    pairing?: string,
  ) {
    const access = await devices.issue(req, reply, user, pairing);
    if (!access) throw new Failure(401, "Account unavailable");
    return signedIn(access);
  }
  app.post("/api/pairing", { config: authLimit }, async (req) => {
    await current(req);
    const code = token().slice(0, 12).toUpperCase();
    const inserted = await db.query(
      `INSERT INTO pairing(digest,issuer,expires)
      SELECT $1,id,now()+interval '2 minutes' FROM sessions WHERE digest=$2 AND expires>now() AND access_expires>now()
      ON CONFLICT(issuer) DO UPDATE SET digest=excluded.digest,expires=excluded.expires RETURNING issuer`,
      [digest(code), session(req)],
    );
    if (!inserted.length) throw new Failure(401, "Sign in to continue");
    return { code };
  });
  // The issuer can only inspect or cancel the exact code it displayed. A delayed
  // request from another tab must never invalidate a newer code.
  const issuedPair =
    "p.issuer=s.id AND s.digest=$1 AND p.digest=$2 AND p.expires>now() AND s.expires>now()";
  app.post("/api/pairing/status", { schema: body(contract.pairing) }, async (req) => {
    await current(req);
    const { code } = contract.pairing.parse(req.body);
    const [row] = await db.query<{ remaining: number }>(
      `SELECT ceil(extract(epoch FROM least(p.expires,s.expires)-now()))::int AS remaining
       FROM pairing p,sessions s WHERE ${issuedPair}`,
      [session(req), digest(code.toUpperCase())],
    );
    return { remaining: row?.remaining ?? 0 };
  });
  app.post("/api/pairing/cancel", { schema: body(contract.pairing) }, async (req) => {
    await current(req);
    const { code } = contract.pairing.parse(req.body);
    const removed = await db.query(
      `DELETE FROM pairing p USING sessions s WHERE ${issuedPair} RETURNING p.issuer`,
      [session(req), digest(code.toUpperCase())],
    );
    return { cancelled: removed.length === 1 };
  });
  const validPair = `p.digest=$1 AND p.issuer=s.id AND s.account=a.id AND NOT a.disabled
    AND s.expires>now() AND p.expires>now()`;
  app.post(
    "/api/pairing/preview",
    { config: authLimit, schema: body(contract.pairing) },
    async (req) => {
      const { code } = contract.pairing.parse(req.body);
      const [account] = await db.query(
        `SELECT a.username FROM pairing p,sessions s,accounts a WHERE ${validPair}`,
        [digest(code.toUpperCase())],
      );
      if (!account) throw new Failure(401, "Invalid or expired pairing code");
      return account;
    },
  );
  app.post(
    "/api/pairing/redeem",
    { config: authLimit, schema: body(contract.redemption) },
    async (req, reply) => {
      if (await devices.active(req))
        throw new Failure(409, "Already signed in. Reload to continue with your account.");
      const { code, username } = contract.redemption.parse(req.body);
      const pairing = digest(code.toUpperCase());
      const [user] = await db.query<{ id: number; password: string }>(
        `SELECT a.id,a.password FROM pairing p,sessions s,accounts a
         WHERE ${validPair} AND ($2::text IS NULL OR a.username=$2)`,
        [pairing, username ?? null],
      );
      if (!user) throw new Failure(401, "Invalid or expired pairing code");
      return issue(req, reply, user, pairing);
    },
  );
  app.get("/api/devices", async (req) => {
    const user = await current(req);
    return listDevices(db.query, user.id, session(req));
  });

  app.post(
    "/api/devices/sign-out-others",
    { schema: body(contract.signOutOthers) },
    async (req, reply) => {
      const user = await current(req);
      const { review } = contract.signOutOthers.parse(req.body);
      await signOutOthers(db, user.id, session(req), review);
      return reply.code(204).send();
    },
  );

  app.put(
    "/api/devices/:id/name",
    { schema: { params, ...body(contract.deviceName) } },
    async (req) => {
      const user = await current(req);
      const { name } = contract.deviceName.parse(req.body);
      const [device] = await db.query(
        "UPDATE sessions SET name=$1 WHERE id=$2 AND account=$3 AND expires>now() RETURNING name",
        [name?.trim() ?? null, itemId(req), user.id],
      );
      if (!device) throw new Failure(404, "Device unavailable");
      return device;
    },
  );

  app.delete("/api/devices/:id", { schema: { params } }, async (req, reply) => {
    const user = await current(req);
    const rows = await db.query(
      "DELETE FROM sessions WHERE id=$1 AND account=$2 AND digest<>$3 RETURNING id",
      [itemId(req), user.id, session(req)],
    );
    if (!rows.length) throw new Failure(404, "Device unavailable");
    return reply.code(204).send();
  });
  for (const [path, schema, column] of [
    ["device-limit", contract.limit, "device_limit"],
    ["playback-limit", contract.playbackLimit, "playback_limit"],
  ] as const) {
    app.put(`/api/users/:id/${path}`, { schema: { params, ...body(schema) } }, async (req) => {
      const actor = await current(req, true);
      const change = schema.parse(req.body);
      const value = "deviceLimit" in change ? change.deviceLimit : change.playbackLimit;
      const id = itemId(req);
      return db.transaction(async (q) => {
        const [member] = await q<Account>(
          `UPDATE accounts SET ${column}=$1 WHERE id=$2 AND NOT admin RETURNING ${accountFields}`,
          [value, id],
        );
        if (!member) throw new Failure(404, "User not found");
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
          actor.id,
          JSON.stringify(change),
          id,
        ]);
        return member;
      });
    });
  }

  app.get("/api/users/:id/devices", { schema: { params } }, async (req) => {
    await current(req, true);
    const id = itemId(req);
    if (!(await db.query("SELECT id FROM accounts WHERE id=$1 AND NOT admin", [id])).length)
      throw new Failure(404, "User not found");
    return listDevices(db.query, id);
  });

  app.delete(
    "/api/users/:id/devices/:device",
    { schema: { params: contract.schema(contract.memberDevice) } },
    async (req, reply) => {
      const actor = await current(req, true);
      const { id, device } = contract.memberDevice.parse(req.params);
      await db.transaction(async (q) => {
        const removed = await q(
          `DELETE FROM sessions s USING accounts a WHERE s.account=a.id AND NOT a.admin
           AND s.account=$1 AND s.id=$2 AND s.expires>now() RETURNING s.id`,
          [id, device],
        );
        if (!removed.length) throw new Failure(404, "Device unavailable");
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
          actor.id,
          JSON.stringify({ action: "device_revoked", device }),
          id,
        ]);
      });
      return reply.code(204).send();
    },
  );
  app.post("/api/logout", async (req, reply) => {
    await devices.logout(req, reply);
    return reply.code(204).send();
  });
  app.post("/api/refresh", { config: authLimit }, async (req, reply) => {
    if (!(await devices.rotate(req, reply))) throw new Failure(401, "Sign in to continue");
    return reply.code(204).send();
  });
  app.get("/api/me", async (req) => ({
    ...(await current(req)),
    ...compatibility,
    familyVersion: 2,
    guideArtwork: true,
    bufferedPause: true,
    catalogVersion: 3,
    syncVersion,
  }));
  registerAppearance(app, db, current);
  registerTemplates(app, db, current);
  app.put(
    "/api/users/:id/password",
    { schema: { params, ...body(contract.passwordReset) }, config: authLimit },
    async (req, reply) => {
      const actor = await current(req, true);
      const { adminPassword, newPassword } = contract.passwordReset.parse(req.body);
      const [owner] = await db.query<{ password: string }>(
        "SELECT password FROM accounts WHERE id=$1 AND admin",
        [actor.id],
      );
      if (!owner || !(await matches(adminPassword, owner.password)))
        throw new Failure(403, "Check your administrator password");
      if (adminPassword === newPassword)
        throw new Failure(400, "Choose a password different from the administrator password");
      const secret = await hash(newPassword);
      const target = itemId(req);
      await db.transaction(async (q) => {
        const [active] = await q(
          `SELECT 1 FROM accounts a JOIN sessions s ON a.id=s.account
          WHERE a.id=$1 AND a.admin AND NOT a.disabled AND a.password=$2
          AND s.digest=$3 AND s.expires>now() AND s.access_expires>now() FOR SHARE`,
          [actor.id, owner.password, session(req)],
        );
        if (!active) throw new Failure(401, "Sign in to continue");
        const [updated] = await q(
          "UPDATE accounts SET password=$1 WHERE id=$2 AND NOT admin RETURNING id",
          [secret, target],
        );
        if (!updated) throw new Failure(404, "User not found");
        await q("DELETE FROM sessions WHERE account=$1", [target]);
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,'password_reset',$2)", [
          actor.id,
          target,
        ]);
      });
      return reply.code(204).send();
    },
  );
  app.get(
    "/api/users/page",
    { schema: { querystring: contract.schema(contract.accountSearch) } },
    async (req) => {
      await current(req, true);
      return accountPage(db, req.query);
    },
  );
  app.get("/api/users", async (req) => {
    await current(req, true);
    return db.query(`SELECT ${accountFields} FROM accounts ORDER BY id`);
  });
  app.post("/api/users", { schema: body(contract.createUser) }, async (req, reply) => {
    const actor = await current(req, true);
    const { username, password, newProfile, grants = [] } = contract.createUser.parse(req.body);
    const pinHash = newProfile?.pin ? await hash(newProfile.pin) : null;
    const secret = await hash(password);
    const user = await db.transaction(async (q) => {
      const [created] = await q<Account>(
        `INSERT INTO accounts(username,password) VALUES($1,$2) ON CONFLICT DO NOTHING RETURNING ${accountFields}`,
        [username.toLowerCase(), secret],
      );
      if (!created) throw new Failure(409, "Username already in use");
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,'created',$2)", [
        actor.id,
        created.id,
      ]);
      if (newProfile) await provision(q, created, newProfile, pinHash);
      if (grants.length) await lockAssignments(q);
      for (const grant of grants.sort((a, b) => a.profile - b.profile)) {
        const [row] = await q(
          "UPDATE profiles SET revision=revision+1 WHERE id=$1 AND revision=$2 RETURNING id",
          [grant.profile, grant.revision],
        );
        if (!row) throw new Failure(409, "Review the selected profiles and try again");
        await q(
          "INSERT INTO profile_access(account,profile,settings,sources) VALUES($1,$2,$3,$4)",
          [created.id, grant.profile, !!grant.settings, !!grant.sources],
        );
        await audit(q, actor.id, "profile_access", grant.profile, created.id);
      }
      return created;
    });
    return reply.code(201).send(user);
  });
  app.delete("/api/users/:id", { schema: { params } }, async (req) => {
    const actor = await current(req, true);
    const id = itemId(req);
    return db.transaction(async (q) => {
      const [member] = await q<{ admin: boolean }>(
        "SELECT admin FROM accounts WHERE id=$1 FOR UPDATE",
        [id],
      );
      if (!member) throw new Failure(404, "User not found");
      if (member.admin || actor.id === id)
        throw new Failure(403, "Transfer ownership before deleting the administrator.");
      await q(
        "UPDATE profiles SET revision=revision+1 WHERE id IN (SELECT profile FROM profile_access WHERE account=$1)",
        [id],
      );
      // Preserve audit events under a non-reusable number when a name becomes available again.
      await q("INSERT INTO audit(actor,action,subject) VALUES($1,'account_removed',$2)", [
        actor.id,
        id,
      ]);
      await q("UPDATE audit SET removed_actor=actor,actor=null WHERE actor=$1", [id]);
      await q("UPDATE audit SET removed_subject=subject,subject=null WHERE subject=$1", [id]);
      await q("DELETE FROM accounts WHERE id=$1", [id]);
      return { removed: true };
    });
  });
  app.put(
    "/api/users/:id",
    { schema: { params, ...body(contract.accountUpdate) } },
    async (req) => {
      const actor = await current(req, true);
      const { canImport, disabled } = contract.accountUpdate.parse(req.body);
      return db.transaction(async (q) => {
        const [user] = await q<Account>(
          `UPDATE accounts SET can_import=coalesce($1,can_import), disabled=$2 WHERE id=$3 AND NOT admin RETURNING ${accountFields}`,
          [canImport ?? null, disabled, itemId(req)],
        );
        if (!user) throw new Failure(404, "User not found");
        if (canImport !== undefined)
          await q(
            "UPDATE profile_access SET sources=$1 WHERE profile=(SELECT id FROM profiles WHERE created_for=$2) AND account=$2",
            [canImport ?? null, user.id],
          );
        if (disabled) await q("DELETE FROM sessions WHERE account=$1", [user.id]);
        await q("INSERT INTO audit(actor,action,subject) VALUES($1,$2,$3)", [
          actor.id,
          JSON.stringify({ canImport, disabled }),
          user.id,
        ]);
        return user;
      });
    },
  );
  app.get(
    "/api/audit",
    { schema: { querystring: contract.schema(contract.audit) } },
    async (req) => {
      await current(req, true);
      const { before } = contract.audit.parse(req.query);
      const rows = await db.query<AuditRow>(
        `SELECT e.id,e.created,e.action,coalesce(u.username,'Deleted user #'||e.removed_subject::text) AS username,
       coalesce(a.username,'Deleted user #'||e.removed_actor::text) AS actor,
       CASE WHEN e.action IN ('profile_created','profile_access','profile_changed','profile_settings','profile_removed') THEN
         coalesce((SELECT 'Profile ' || name FROM profiles WHERE id=e.resource),'Deleted profile #' || e.resource::text)
       WHEN e.action IN ('connection_changed','connection_reveal','connection_removed') THEN
         'Connection #' || e.resource::text END AS resource
       FROM audit e LEFT JOIN accounts u ON e.subject=u.id
       LEFT JOIN accounts a ON e.actor=a.id
       WHERE ($1::integer IS NULL OR e.id < $1) ORDER BY e.id DESC LIMIT 50`,
        [before ?? null],
      );
      return rows.map(auditEntry);
    },
  );
  const art = registerArt(app, db, options.origin, addresses.open);
  registerPlaylists(app, db, scoped, addresses.seal, addresses.open, art);
  registerChannelGroups(app, db, editProfile);
  registerChannelLabels(app, db, editProfile);
  registerChannelLogos(
    app,
    db,
    (req) => (req.method === "PUT" ? editProfile(req) : scoped(req)),
    addresses.open,
    art,
  );
  registerChannelOrder(app, db, editProfile);
  registerHiddenChannels(app, db, editProfile);
  app.addContentTypeParser("text/plain", (_req, stream, done) => done(null, stream));
  app.post(
    "/api/playlist",
    {
      schema: {
        description:
          "Stream an authorized M3U file as text/plain. Completed batches survive interrupted imports.",
        consumes: ["text/plain"],
      },
    },
    async (req) => {
      const user = await scoped(req);
      if (!user.canImport)
        throw new Failure(403, "Playlist imports are managed by your administrator");
      return ingest(db, user.id, limitedPlaylist(req), addresses.seal);
    },
  );
  app.get(
    "/api/media/:id/episodes",
    { schema: { params, querystring: contract.schema(contract.episodeCursor) } },
    async (req) => {
      const owner = (await scoped(req)).id;
      const { playlist, after } = contract.episodeCursor.parse(req.query);
      const items = await db.query(
        `SELECT DISTINCT ON(i.season,i.episode) i.media AS id,i.playlist,i.title,i.season,i.episode,
                m.seconds,i.duration,m.completed AS watched
         FROM active_items a JOIN playlists s ON s.id=a.playlist
         JOIN active_items i ON i.series=a.series JOIN playlists p ON p.id=i.playlist
         JOIN media m ON m.id=i.media AND m.owner=$3
         WHERE a.media=$1 AND a.playlist=$2 AND a.kind='episode' AND s.enabled AND s.owner=$3
         AND i.kind='episode' AND p.enabled AND p.owner=$3 AND i.season>0
         AND (i.season,i.episode)>($4,$5)
         ORDER BY i.season,i.episode,i.media,p.quick DESC,p.id LIMIT 200`,
        [itemId(req), playlist, owner, Math.floor(after / 100000), after % 100000],
      );
      return { items };
    },
  );
  app.get(
    "/api/library/versions",
    { schema: { querystring: contract.schema(contract.catalogCursor) } },
    async (req) => {
      const owner = (await scoped(req)).id;
      const { after, word, providers, playlist, kind } = contract.catalogCursor.parse(req.query);
      // LIKE allows a trigram index to find candidates. Escape user text literally.
      // Provider tags embedded in titles still require the original case.
      const values: unknown[] = [owner, after, playlist ?? null];
      const category = kind ? "m.kind=$" + values.push(kind) : "m.kind IN ('vod','episode')";
      const match: string[] = [];
      if (word) {
        match.push(
          "lower(m.title) LIKE lower($" + values.push(literalPattern(word)) + ") ESCAPE '!'",
        );
        if (providers) {
          const tags = [...new Set(providers.split(","))];
          match.push("lower(m.provider)=ANY($" + values.push(tags) + "::text[])");
          const patterns = values.push(tags.map((tag) => `%${tag}%`));
          match.push(
            `(lower(m.title) LIKE ANY($${patterns}::text[]) AND m.title LIKE ANY($${patterns}::text[]))`,
          );
        }
      }
      // One playable version per address. Resolve the same membership as episode playback.
      const items = await db.query<Record<string, unknown>>(
        `SELECT /* library.versions */ m.id,m.title,m.kind,m.provider,pick.name,pick.playlist,pick.connection,pick."connectionKind",pick.mode,
                pick.category,pick.duration,pick.series,pick.season,pick.episode
         FROM media m JOIN LATERAL (
           SELECT p.id AS playlist,p.name,p.connection,c.kind AS "connectionKind",c.mode,i.category,i.duration,i.series,i.season,i.episode
           FROM active_items i JOIN playlists p ON p.id=i.playlist LEFT JOIN connections c ON c.id=p.connection
           WHERE i.media=m.id AND p.enabled AND p.owner=m.owner AND ($3::int IS NULL OR p.id=$3) ORDER BY p.quick DESC,p.id LIMIT 1
         ) pick ON true
         WHERE m.owner=$1 AND m.id>$2 AND m.visible AND ${category}
         ${match.length ? "AND (" + match.join(" OR ") + ")" : ""}
         ORDER BY m.id LIMIT 200`,
        values,
      );
      return {
        items: items.map(({ connection, connectionKind, mode, ...item }) =>
          connection ? { ...item, connection, connectionKind, mode } : item,
        ),
      };
    },
  );
  app.get(
    "/api/library",
    { schema: { querystring: contract.schema(contract.filters) } },
    async (req) => libraryPage((await scoped(req)).id, contract.filters.parse(req.query)),
  );
  app.get(
    "/api/guide/groups",
    { schema: { querystring: contract.schema(contract.guideGroups) } },
    async (req) => guideGroups(db, (await scoped(req)).id, contract.guideGroups.parse(req.query)),
  );
  app.get(
    "/api/guide/channels",
    { schema: { querystring: contract.schema(contract.guideChannels) } },
    async (req) =>
      searchChannels(db, (await scoped(req)).id, contract.guideChannels.parse(req.query)),
  );
  app.get(
    "/api/guide/search",
    { schema: { querystring: contract.schema(contract.guideSearch) } },
    async (req) => searchGuide(db, (await scoped(req)).id, contract.guideSearch.parse(req.query)),
  );
  app.get(
    "/api/guide/artwork",
    { schema: { querystring: contract.schema(contract.guideArtwork) } },
    async (req) =>
      programmeArtwork(
        db,
        (await scoped(req)).id,
        contract.guideArtwork.parse(req.query),
        addresses.open,
        (playlist, value) => art(req, playlist, value),
      ),
  );
  app.get(
    "/api/guide/channel",
    { schema: { querystring: contract.schema(contract.guideChannel) } },
    async (req) => {
      const owner = (await scoped(req)).id;
      const scope = contract.guideChannel.parse(req.query);
      return libraryPage(
        owner,
        { kind: "live", playlist: scope.playlist },
        { ...scope, ordered: true, nowNext: true },
      );
    },
  );
  // A separate route prevents older servers from ignoring the number and
  // accidentally returning the first live channel.
  app.get(
    "/api/guide/number",
    { schema: { querystring: contract.schema(contract.guideNumber) } },
    async (req) => {
      const owner = (await scoped(req)).id;
      const scope = contract.guideNumber.parse(req.query);
      return libraryPage(
        owner,
        { kind: "live", playlist: scope.playlist },
        {
          ...scope,
          ordered: true,
          nowNext: true,
          start: Math.floor(Date.now() / 1000),
        },
      );
    },
  );
  app.get(
    "/api/guide",
    { schema: { querystring: contract.schema(contract.guideWindow) } },
    async (req) => {
      const owner = (await scoped(req)).id;
      const window = contract.guideWindow.parse(req.query);
      return libraryPage(
        owner,
        { kind: "live", playlist: window.playlist, after: window.after },
        window,
      );
    },
  );

  async function libraryPage(
    owner: number,
    { kind, q, after, playlist }: ReturnType<typeof contract.filters.parse>,
    window?: ReturnType<typeof contract.guideWindow.parse> & { number?: number; media?: number },
  ) {
    const limit = window ? 12 : 50;
    // Older guide clients assume monotonically increasing media IDs.
    const ordered = window ? window.ordered === true : kind === "live";
    const history = kind === "liveHistory";
    const scopedLive = playlist !== undefined && kind === "live" && ordered;
    const order = history ? "live_watched" : ordered ? channelPosition : "id";
    if (window?.anchor !== undefined) {
      if (!ordered || after) throw new Failure(400, "Use an ordered guide without an after cursor");
      const [row] = await db.query<{ cursor: number }>(
        `SELECT ${order}-1 AS cursor FROM media WHERE owner=$1 AND id=$2`,
        [owner, window.anchor],
      );
      after = row?.cursor ?? 0;
    }
    const values: unknown[] = [owner, after ?? 0];

    // Each source keeps its own labels while viewing state belongs to the shared media ID.
    const playlistParam = playlist === undefined ? 0 : values.push(playlist);
    function librarySource(seek = false) {
      if (!playlistParam) return "media";
      // Keep short pages driven by playlist membership. A merge join by media ID
      // can otherwise walk every movie before reaching the first channel.
      const membership = seek
        ? "JOIN LATERAL (SELECT * FROM media WHERE id=i.media AND owner=p.owner LIMIT 1) m ON true"
        : "JOIN media m ON m.id=i.media AND m.owner=p.owner";
      return `(
        SELECT i.media AS id,m.owner,m.visible,m.seconds,m.revision,m.favorite,m.completed,
               i.title,i.kind,i.category,i.provider,i.duration,m.channel_name,m.channel_number,m.channel_position,m.live_watched
        FROM active_items i JOIN playlists p ON p.id=i.playlist
        ${membership}
        WHERE p.enabled AND p.owner=$1 AND p.id=$${playlistParam}
      ) scoped`;
    }
    const source = librarySource();
    let where = `owner=$1 AND visible AND ${shownChannels()}`;
    if (kind === "favorites") where += " AND favorite";
    else if (kind === "continue") where += " AND seconds>0";
    else if (history) where += " AND kind='live' AND live_watched IS NOT NULL";
    else if (kind) where += ` AND kind=$${values.push(kind)}`;
    if (window?.media !== undefined) where += ` AND id=$${values.push(window.media)}`;
    if (window?.number !== undefined) where += ` AND channel_number=$${values.push(window.number)}`;
    if (window?.favorites) where += " AND favorite";
    if (window?.group !== undefined) where += ` AND category=$${values.push(window.group)}`;
    where += channelGroupFilter("id", window?.customGroup, values);
    if (q) {
      const term = `plainto_tsquery('simple',$${values.push(q)})`;
      where += ` AND (to_tsvector('simple',title || ' ' || category) @@ ${term}
        OR (kind='live' AND (channel_name IS NOT NULL OR channel_number IS NOT NULL)
          AND to_tsvector('simple',${channelTitle()} || ' ' || category) @@ ${term}))`;
    }

    // For unmodified lineups, seek through the playlist's live membership
    // index directly. Shared URLs can have a different kind in another playlist.
    const seekOrder =
      scopedLive &&
      !(
        await db.query(
          "SELECT 1 FROM media WHERE owner=$1 AND visible AND channel_position IS NOT NULL LIMIT 1",
          [owner],
        )
      ).length
        ? "id"
        : order;
    const byMembership =
      scopedLive &&
      seekOrder === "id" &&
      !window?.favorites &&
      !window?.number &&
      !window?.customGroup &&
      !q;
    const pageSource = librarySource(byMembership);
    const seek = history && after ? "live_watched<$2" : `${seekOrder}>$2`;
    const rows = await db.query<GuideItem & { channelPosition?: number; visit?: number }>(
      `SELECT ${window ? "/* guide.page */" : "/* library.page */"} id,${channelTitle()} AS title,kind,category AS "group",provider AS "providerId",seconds,revision,favorite,duration,completed AS watched
         ${history ? ",live_watched AS visit" : ordered ? `,${order} AS "channelPosition"` : ""}
       FROM ${pageSource} WHERE ${where} AND ${seek} ORDER BY ${seekOrder} ${history ? "DESC" : ""} LIMIT ${limit + 1}`,
      values,
    );
    const items = rows.slice(0, limit);
    await attachGuide(db, owner, items, playlist, window?.start, window?.nowNext);
    const last = items.at(-1);
    const next = rows.length > limit ? (last?.visit ?? last?.channelPosition ?? last?.id) : null;
    // An enabled playlist's active memberships are visible by construction
    // (see applySelection and reconcile). Count them without joining every media
    // row when neither the order nor the filters depend on media state.
    const countSource = byMembership
      ? `(
        SELECT i.media AS id,p.owner,p.enabled AS visible,i.kind,i.category
        FROM active_items i JOIN playlists p ON p.id=i.playlist
        WHERE p.id=$${playlistParam}
      ) memberships`
      : source;
    const [counts] = window?.totals
      ? await db.query<{ total: number; preceding: number }>(
          `SELECT /* guide.totals */ count(*)::int AS total, count(*) FILTER (WHERE ${seekOrder}<=$2)::int AS preceding FROM ${countSource} WHERE ${where}`,
          values,
        )
      : [];
    if (!window || !after) return { items, next, ...counts };
    // A search jump can land arbitrarily deep in the guide. Seek back one
    // page with the same filters, without counting or visiting earlier pages.
    const earlier = await db.query<{ id: number }>(
      `SELECT /* guide.previous */ ${seekOrder} AS id FROM ${pageSource} WHERE ${where} AND ${seekOrder}<=$2 ORDER BY ${seekOrder} DESC LIMIT ${limit + 1}`,
      values,
    );
    return { items, next, ...counts, previous: earlier.length ? (earlier[limit]?.id ?? 0) : null };
  }

  app.get("/api/home", async (req) => {
    const owner = (await scoped(req)).id;
    const shelves = await home(db, owner);
    if (shelves) await attachGuide(db, owner, Object.values(shelves).flat());
    return shelves;
  });
  registerPlayback(app, db, scoped, addresses.open, relay, requestProvider);
  app.get(
    "/api/media/:id/tracks",
    { schema: { params }, config: { rateLimit: { max: 90, timeWindow: "1 minute" } } },
    async (req, reply) => {
      const user = await scoped(req);
      reply.header("Cache-Control", "private, no-store");
      return sourceTracks(db.query, user.id, itemId(req), addresses.open, requestProvider);
    },
  );
  app.get("/api/media/:id", { schema: { params } }, async (req) => {
    const user = await scoped(req);
    const [row] = await db.query<{ seconds: number; revision: number }>(
      "SELECT seconds,revision FROM media WHERE id=$1 AND owner=$2 AND visible",
      [itemId(req), user.id],
    );
    if (!row) throw new Failure(404, "Media not found");
    return row;
  });
  app.put(
    "/api/media/:id/favorite",
    { schema: { params, ...body(contract.favorite) } },
    async (req) => {
      const user = await scoped(req);
      const [row] = await db.query(
        "UPDATE media SET favorite=$1 WHERE id=$2 AND owner=$3 AND visible RETURNING favorite",
        [contract.favorite.parse(req.body).favorite, itemId(req), user.id],
      );
      if (!row) throw new Failure(404, "Media not found");
      return row;
    },
  );
  app.put(
    "/api/media/:id/progress",
    { schema: { params, ...body(contract.position) } },
    async (req) => {
      const user = await scoped(req);
      const { seconds, revision, watched = false } = contract.position.parse(req.body);
      if (watched && seconds !== 0) throw new Failure(400, "A watched title has no resume point");
      const [saved] = await db.query<{ revision: number }>(
        `UPDATE media SET seconds=$1,completed=$5,revision=revision+1,progress_updated=statement_timestamp()
        WHERE id=$2 AND owner=$3 AND visible AND revision=$4 AND EXISTS(
          SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist
          WHERE i.media=$2 AND p.owner=$3 AND p.enabled AND i.kind IN ('vod','episode'))
        RETURNING seconds,revision,completed AS watched`,
        [seconds, itemId(req), user.id, revision, watched],
      );
      if (!saved) throw new Failure(409, "Playback changed. Reopen this title to sync.");
      void reportProgress(
        db,
        addresses.open,
        user.id,
        itemId(req),
        seconds,
        watched,
        saved.revision,
      ).catch(() => {});
      return saved;
    },
  );
  if (options.web)
    await app.register(files, {
      root: options.web,
      preCompressed: true,
      setHeaders(reply, path) {
        // Only Vite content hashes are immutable. Revalidate HTML on every visit.
        if (/[\\/]assets[\\/][\w-]+-[\w-]{8}\.(js|css)(\.(br|gz))?$/.test(path))
          reply.header("Cache-Control", "public, max-age=31536000, immutable");
      },
    });
  return app;
}
