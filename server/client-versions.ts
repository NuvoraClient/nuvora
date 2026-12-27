import { randomUUID } from "node:crypto";
import type { IncomingHttpHeaders } from "node:http";
import type { FastifyInstance, FastifyRequest } from "fastify";
import { z } from "zod";
import { canRemind, type DeviceVersion, supported } from "../core/releases.ts";
import { schema } from "../packages/api/contracts.ts";
import type { Database } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { session } from "./sessions.ts";

// Client declarations are compatibility hints, never credentials. Continue to
// accept legacy API consumers and the last pre-updater APK.
export function incompatible(headers: IncomingHttpHeaders) {
  const value = headers["x-nuvora-client"];
  if (value === undefined) {
    const legacy = /^Nuvora Android\/0\.2\.0-beta\.([123])$/.exec(headers["user-agent"] ?? "");
    return !!legacy && (legacy[1] !== "3" || !supported(4, 4));
  }
  const match =
    typeof value === "string" && /^android\/([1-9]\d{0,9})\/([1-9]\d{0,8})$/.exec(value);
  return !match || !supported(Number(match[1]), Number(match[2]));
}

const version = z
  .string()
  .max(48)
  .regex(/^\d+\.\d+\.\d+(?:-beta\.\d+)?$/);
const number = z.int().positive().max(2147483647);
const report = z.union([
  z.strictObject({ platform: z.literal("web"), version }),
  z.strictObject({
    platform: z.literal("android"),
    version,
    build: number,
    protocol: number,
    latest: z.strictObject({ version, build: number }).nullable(),
    checkedAt: z.int().nonnegative().nullable(),
    result: z.enum([
      "unknown",
      "checked",
      "check-failed",
      "download-failed",
      "install-failed",
      "cancelled",
      "installed",
    ]),
    acknowledge: z
      .string()
      .regex(/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/)
      .optional(),
  }),
]);
const selection = z.strictObject({ devices: z.array(number).min(1).max(200) });

export function registerClientVersions(
  app: FastifyInstance,
  db: Database,
  current: (req: FastifyRequest, admin?: boolean) => Promise<{ id: number }>,
) {
  app.post("/api/devices/version", { schema: { body: schema(report) } }, async (req) => {
    const actor = await current(req);
    const data = report.parse(req.body);
    const { acknowledge, ...client } =
      data.platform === "android" ? data : { ...data, acknowledge: undefined };
    if (
      client.platform === "android" &&
      req.headers["x-nuvora-client"] !== `android/${client.build}/${client.protocol}`
    )
      throw new Failure(400, "Mismatched client build");
    const [row] = await db.query<{ reminder: string | null }>(
      `UPDATE sessions SET client=$1, reported=now(),
       reminder=CASE WHEN reminder=$2 OR $3 THEN NULL ELSE reminder END
       WHERE digest=$4 AND account=$5 AND expires>now() AND access_expires>now()
       RETURNING reminder`,
      [
        JSON.stringify(client),
        acknowledge ?? null,
        client.platform === "web" || (client.latest != null && client.latest.build <= client.build),
        session(req),
        actor.id,
      ],
    );
    if (!row) throw new Failure(401, "Sign in to continue");
    return row;
  });

  app.post("/api/devices/remind-update", { schema: { body: schema(selection) } }, async (req) => {
    const actor = await current(req, true);
    const ids = [...new Set(selection.parse(req.body).devices)];
    return db.transaction(async (q) => {
      const rows = await q<DeviceVersion & { account: number }>(
        "SELECT id,account,client,reminder FROM sessions WHERE id=ANY($1::int[]) AND expires>now() ORDER BY id FOR UPDATE",
        [ids],
      );
      if (rows.length !== ids.length || !rows.every(canRemind))
        throw new Failure(409, "Device status changed. Refresh and try again.");
      for (const row of rows) {
        await q("UPDATE sessions SET reminder=$1 WHERE id=$2", [randomUUID(), row.id]);
        await q("INSERT INTO audit(actor,subject,action) VALUES($1,$2,$3)", [
          actor.id,
          row.account,
          JSON.stringify({ action: "update_reminder", device: row.id }),
        ]);
      }
      return { queued: rows.length };
    });
  });
}
