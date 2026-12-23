import { statfs } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import type { ServerOverview } from "../core/overview.ts";
import type { Database } from "../packages/database/index.ts";

async function storage(home?: string) {
  if (!home) return null;
  try {
    const { blocks, bavail, bsize } = await statfs(home);
    if (blocks > 0) return { totalBytes: blocks * bsize, availableBytes: bavail * bsize };
  } catch {
    // Filesystem capacity can be unavailable even while the database is healthy.
  }
  return null;
}

async function snapshot(db: Database, home?: string): Promise<ServerOverview> {
  const started = performance.now();
  const cpu = process.cpuUsage();
  const [[counts], disk] = await Promise.all([
    db.query<Pick<ServerOverview, "accounts" | "library" | "databaseBytes" | "activePlaybacks">>(`
      WITH devices AS (
        SELECT count(DISTINCT s.account) AS signed_in,count(*) AS sessions
        FROM sessions s JOIN accounts a ON a.id=s.account
        WHERE NOT a.disabled AND s.expires>now()
      )
      SELECT pg_database_size(current_database())::float8 AS "databaseBytes",
        (SELECT count(*)::int FROM playbacks p JOIN sessions s ON p.device=s.id
          JOIN accounts a ON a.id=s.account
          WHERE NOT a.disabled AND NOT p.paused AND p.expires>now() AND s.expires>now()) AS "activePlaybacks",
        json_build_object(
          'total', (SELECT count(*) FROM accounts),
          'disabled', (SELECT count(*) FROM accounts WHERE disabled),
          'signedIn', (SELECT signed_in FROM devices),
          'devices', (SELECT sessions FROM devices)
        ) AS accounts,
        json_build_object(
          'live', count(*) FILTER (WHERE kind='live'),
          'vod', count(*) FILTER (WHERE kind='vod'),
          'episode', count(*) FILTER (WHERE kind='episode'),
          'radio', count(*) FILTER (WHERE kind='radio')
        ) AS library FROM media`),
    storage(home),
    delay(250),
  ]);
  if (!counts) throw Error("Missing overview");
  const { user, system } = process.cpuUsage(cpu);
  const elapsedMs = performance.now() - started;
  return {
    ...counts,
    sampledAt: new Date().toISOString(),
    uptimeSeconds: Math.floor(process.uptime()),
    cpuPercent: Math.round((user + system) / elapsedMs) / 10,
    memoryBytes: process.memoryUsage.rss(),
    storage: disk,
  };
}

// A large library needs a full count. Share concurrent reads without polling or caching.
export function overviewReader(db: Database, home?: string) {
  let pending: Promise<ServerOverview> | undefined;
  return () => {
    pending ??= snapshot(db, home).finally(() => {
      pending = undefined;
    });
    return pending;
  };
}
