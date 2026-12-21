import type { FastifyReply, FastifyRequest } from "fastify";
import type { Database } from "../packages/database/index.ts";
import { Failure } from "./failure.ts";
import { digest, token } from "./security.ts";

const accessSeconds = 15 * 60;
const defaultSeconds = 12 * 60 * 60;
const refreshCookie = "nuvora_refresh";
export const session = (req: FastifyRequest) => digest(req.cookies.nuvora ?? "");
const refreshDigest = (req: FastifyRequest) => digest(req.cookies[refreshCookie] ?? "");

export function sessions(db: Database, secure: boolean) {
  const policy = { httpOnly: true, sameSite: "strict", secure } as const;

  function setCookies(reply: FastifyReply, access: string, refresh: string, remaining: number) {
    reply.setCookie("nuvora", access, {
      ...policy,
      path: "/",
      maxAge: Math.min(accessSeconds, remaining),
    });
    reply.setCookie(refreshCookie, refresh, { ...policy, path: "/api", maxAge: remaining });
  }

  async function issue(
    req: FastifyRequest,
    reply: FastifyReply,
    user: { id: number; password: string },
    pairing?: string,
  ) {
    const access = token();
    const refresh = token();
    const installation = req.headers["x-nuvora-installation"];
    const preferenceKey =
      typeof installation === "string" && /^[a-f0-9]{32}$/.test(installation)
        ? digest(`${user.id}/${installation}`)
        : null;
    const device = req.headers["user-agent"]?.slice(0, 160) || "Unknown device";
    await db.query("DELETE FROM sessions WHERE expires<=now()");
    const duration = await db.transaction(async (q) => {
      // Serialize sign-ins for this account. Count in a new statement after
      // acquiring the lock so READ COMMITTED includes the preceding sign-in.
      const [account] = await q<{ device_limit: number | null; admin: boolean }>(
        "SELECT device_limit,admin FROM accounts WHERE id=$1 AND NOT disabled AND password=$2 FOR UPDATE",
        [user.id, user.password],
      );
      if (!account) return false;
      // An opt-in determines lifetime only. Client headers never confer privileges.
      const extended =
        !account.admin &&
        preferenceKey &&
        req.headers["x-nuvora-stay-signed-in"] === "1" &&
        !req.headers.origin &&
        !req.headers["sec-fetch-mode"] &&
        device.startsWith("Nuvora Android/");
      const sessionSeconds = extended ? 30 * 86400 : defaultSeconds;
      if (pairing) {
        const used = await q(
          `DELETE FROM pairing p USING sessions s
           WHERE p.digest=$1 AND p.issuer=s.id AND s.account=$2
             AND p.expires>clock_timestamp() AND s.expires>clock_timestamp() RETURNING p.issuer`,
          [pairing, user.id],
        );
        if (!used.length) throw new Failure(401, "Invalid or expired pairing code");
      }
      if (account.device_limit !== null) {
        const [count] = await q<{ total: number }>(
          "SELECT count(*)::int AS total FROM sessions WHERE account=$1 AND expires>clock_timestamp()",
          [user.id],
        );
        if (!count || count.total >= account.device_limit)
          throw new Failure(
            409,
            "Device limit reached. Sign out on another device or ask your administrator.",
          );
      }
      await q(
        `INSERT INTO sessions(digest,account,expires,device,refresh_digest,access_expires,preference_key)
         VALUES($1,$2,now()+make_interval(secs=>$5),$3,$4,now()+make_interval(secs=>$6),$7)`,
        [
          digest(access),
          user.id,
          device,
          digest(refresh),
          sessionSeconds,
          accessSeconds,
          preferenceKey,
        ],
      );
      await q(
        `UPDATE sessions SET profile=(
        SELECT CASE WHEN count(*)=1 AND count(p.pin)=0 THEN min(p.id) END
        FROM profile_access x JOIN profiles p ON p.id=x.profile WHERE x.account=$1
      ) WHERE digest=$2`,
        [user.id, digest(access)],
      );
      return sessionSeconds;
    });
    if (!duration) return false;
    setCookies(reply, access, refresh, duration);
    return digest(access);
  }

  async function rotate(req: FastifyRequest, reply: FastifyReply) {
    if (!req.cookies[refreshCookie]) return false;
    const old = refreshDigest(req);
    const access = token();
    const refresh = token();
    const remaining = await db.transaction(async (q) => {
      // Only one transaction can replace this digest. A later statement at
      // READ COMMITTED also sees a competing rotation that just committed.
      const [row] = await q<{ id: number; remaining: number }>(
        `UPDATE sessions s SET digest=$1,refresh_digest=$2,
           access_expires=least(s.expires,now()+make_interval(secs=>$4))
         FROM accounts a WHERE s.refresh_digest=$3 AND s.expires>now()
           AND a.id=s.account AND NOT a.disabled
         RETURNING s.id,ceil(extract(epoch from s.expires-now()))::integer AS remaining`,
        [digest(access), digest(refresh), old, accessSeconds],
      );
      if (!row) {
        // Commit revocation before reporting the failure to the client.
        await q("DELETE FROM sessions WHERE id=(SELECT device FROM used_refresh WHERE digest=$1)", [
          old,
        ]);
        return 0;
      }
      await q("INSERT INTO used_refresh(digest,device) VALUES($1,$2)", [old, row.id]);
      return row.remaining;
    });
    if (!remaining) return false;
    setCookies(reply, access, refresh, remaining);
    return true;
  }

  async function logout(req: FastifyRequest, reply: FastifyReply) {
    await db.transaction(async (q) => {
      await q("DELETE FROM sessions WHERE digest=$1 OR refresh_digest=$2", [
        session(req),
        refreshDigest(req),
      ]);
      // Logout may have raced a rotation. Invalidate its successor too.
      if (req.cookies[refreshCookie])
        await q("DELETE FROM sessions WHERE id=(SELECT device FROM used_refresh WHERE digest=$1)", [
          refreshDigest(req),
        ]);
    });
    reply.clearCookie("nuvora", { ...policy, path: "/" });
    reply.clearCookie(refreshCookie, { ...policy, path: "/api" });
  }
  async function active(req: FastifyRequest) {
    if (!req.cookies.nuvora && !req.cookies[refreshCookie]) return false;
    const rows = await db.query(
      "SELECT 1 FROM sessions WHERE expires>now() AND (digest=$1 OR refresh_digest=$2)",
      [session(req), refreshDigest(req)],
    );
    return rows.length > 0;
  }
  return { issue, rotate, logout, active };
}
