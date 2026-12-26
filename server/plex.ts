import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import { endpoint } from "../core/connections.ts";
import { plexServers, startPlex } from "../packages/providers/media-login.ts";
import type { ProviderJson } from "../packages/providers/transport.ts";
import { Failure } from "./failure.ts";
import type { Auth } from "./profiles.ts";
import type { vault } from "./security.ts";
import { session } from "./sessions.ts";

type Vault = ReturnType<typeof vault>;
const scope = (req: FastifyRequest, admin: boolean, profile: number) =>
  [session(req), admin, profile].join("/");
const expired = () => new Failure(409, "Restart Plex sign-in for this session.");
const binding = z.object({ scope: z.string(), until: z.number() });
const pin = binding.extend({
  purpose: z.literal("plex-pin"),
  device: z.string(),
  id: z.int().positive(),
});
const selection = binding.extend({ purpose: z.literal("plex-server"), endpoint });

export function plexEndpoint(
  box: Vault,
  ticket: string,
  req: FastifyRequest,
  admin: boolean,
  profile: number,
) {
  try {
    const data = selection.parse(JSON.parse(box.open(ticket)));
    if (data.until <= Date.now() || data.scope !== scope(req, admin, profile)) throw expired();
    return data.endpoint;
  } catch {
    throw expired();
  }
}

export function registerPlex(
  app: FastifyInstance,
  base: string,
  auth: Auth,
  admin: boolean,
  box: Vault,
  request: ProviderJson,
) {
  const check = async (req: FastifyRequest) => {
    const user = await auth(req, admin);
    if (!admin && !user.canImport) throw new Failure(403, "Manage sources permission required");
    return scope(req, admin, user.id);
  };
  app.post(
    base + "/plex/link",
    { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (req) => {
      const scope = await check(req);
      try {
        const { code, ...pending } = await startPlex(request);
        return {
          code,
          ticket: box.seal(JSON.stringify({ ...pending, scope, purpose: "plex-pin" })),
        };
      } catch (cause) {
        throw new Failure(502, "Could not start Plex sign-in. Try again.", { cause });
      }
    },
  );
  app.post(
    base + "/plex/servers",
    { config: { rateLimit: { max: 30, timeWindow: "1 minute" } } },
    async (req) => {
      const scope = await check(req);
      let data: z.infer<typeof pin>;
      try {
        const { ticket } = z.object({ ticket: z.string().max(4096) }).parse(req.body);
        data = pin.parse(JSON.parse(box.open(ticket)));
        if (data.until <= Date.now() || scope !== data.scope) throw expired();
      } catch {
        throw expired();
      }
      try {
        const servers = await plexServers(request, data.device, data.id);
        if (!servers) return { pending: true, servers: [] };
        return {
          pending: false,
          servers: servers.map(({ endpoint, ...info }) => ({
            ...info,
            selection: box.seal(
              JSON.stringify({
                purpose: "plex-server",
                scope,
                endpoint,
                until: Date.now() + 600000,
              }),
            ),
          })),
        };
      } catch (cause) {
        throw new Failure(502, "Could not load Plex servers. Check approval and try again.", {
          cause,
        });
      }
    },
  );
}
