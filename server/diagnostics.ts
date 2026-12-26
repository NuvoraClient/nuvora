import { AsyncLocalStorage } from "node:async_hooks";
import { createHash } from "node:crypto";
import type { FastifyInstance, FastifyRequest } from "fastify";
import type { Database, Query } from "../packages/database/index.ts";
import { ProviderStatus } from "../packages/providers/transport.ts";
import { Failure } from "./failure.ts";

// Driver messages, details and even the first line of a stack can contain data.
const reasons: Record<string, string> = {
  "08006": "Database connection lost",
  "22001": "Value exceeds column length",
  "22003": "Numeric value out of range",
  "22P02": "Invalid database input syntax",
  "23502": "Required column is null",
  "23503": "Foreign key violation",
  "23505": "Unique constraint violation",
  "23514": "Check constraint violation",
  "28P01": "Database authentication failed",
  "40001": "Serialization failure",
  "40P01": "Database deadlock",
  "42501": "Insufficient database privileges",
  "42601": "SQL syntax error",
  "42703": "Undefined column",
  "42P01": "Undefined table",
  "42883": "Undefined function or operator",
  "53100": "Database disk full",
  "53200": "Database out of memory",
  "53300": "Too many database connections",
  "55P03": "Database lock unavailable",
  "57014": "Query cancelled or timed out",
  "57P01": "Database shutting down",
  ECONNREFUSED: "Connection refused",
  ECONNRESET: "Connection reset",
  ENOTFOUND: "Host lookup failed",
  ETIMEDOUT: "Connection timed out",
  ENOSPC: "Disk full",
  EACCES: "Permission denied",
  ENOENT: "File or directory missing",
};
const knownMessages = new Set([
  "Missing playback reservation",
  "Missing playlist",
  "Missing id",
  "Missing overview",
  "Invalid Xtream playlist",
  "Provider response too large",
  "fetch failed",
  "Provider rejected request",
  "Provider origin mismatch",
  "Address unavailable",
  "Invalid endpoint",
  "Invalid portal channel",
  "Portal denied access",
  "File not available",
  "File changed",
  "Cloud request declined",
  "Cloud entry missing",
  "Invalid download",
  "Invalid Xtream catalog",
  "Connection terminated",
  "Connection terminated unexpectedly",
  "Unsupported state or unable to authenticate data",
]);
function identifier(value: unknown) {
  return typeof value === "string" && /^[a-zA-Z_][\w$]{0,62}$/.test(value) ? value : undefined;
}

export function describeError(error: unknown, depth = 0): Record<string, unknown> {
  if (!(error instanceof Error)) return { type: "UnknownError" };
  const e = error as NodeJS.ErrnoException & {
    table?: string;
    column?: string;
    constraint?: string;
    position?: string;
  };
  const code =
    typeof e.code === "string" &&
    /^(?:[0-9A-Z]{5}|E[A-Z_]{2,40}|(?:ERR|FST|UND)_[A-Z_0-9]{1,48})$/.test(e.code)
      ? e.code
      : undefined;
  const frames = e.stack
    ?.split("\n")
    .filter((line) => line.startsWith("    at "))
    .map((line) => line.match(/\/((?:server|packages|core)\/[\w/-]+\.(?:ts|js):\d+:\d+)\)?$/)?.[1])
    .filter(Boolean)
    .slice(0, 5);
  return {
    type: identifier(e.name === "Error" ? e.constructor.name : e.name) ?? "Error",
    code,
    providerStatus: e instanceof ProviderStatus ? e.status : undefined,
    query: failed.get(error),
    message:
      error instanceof Failure || knownMessages.has(e.message)
        ? e.message
        : (code && reasons[code]) || "Unexpected failure (message withheld)",
    table: identifier(e.table),
    column: identifier(e.column),
    constraint: identifier(e.constraint),
    position: e.position && /^\d{1,9}$/.test(e.position) ? Number(e.position) : undefined,
    frames,
    cause: depth < 2 && e.cause instanceof Error ? describeError(e.cause, depth + 1) : undefined,
  };
}

function statement(sql: string) {
  return {
    operation: sql.match(/^\s*(SELECT|WITH|INSERT|UPDATE|DELETE|COPY)\b/i)?.[1]?.toUpperCase(),
    queryId: createHash("sha256").update(sql).digest("hex").slice(0, 12),
    label: sql.match(/\/\* (guide\.[a-z]+|library\.(?:page|versions)|playlist\.shows) \*\//)?.[1],
  };
}

type Timings = { count: number; total: number; max: number; sql: string };
const failed = new WeakMap<Error, ReturnType<typeof statement>>();
function context(req: FastifyRequest, status: number, elapsed: number) {
  return {
    requestId: req.id,
    method: req.method,
    route: req.routeOptions.url ?? "unmatched",
    status,
    durationMs: Math.round(elapsed),
  };
}

export function logError(req: FastifyRequest, status: number, elapsed: number, error: Error) {
  console.error(
    JSON.stringify({
      event: "server_error",
      ...context(req, status, elapsed),
      ...describeError(error),
    }),
  );
}

export function diagnostics(app: FastifyInstance, db: Database, threshold = 250): Database {
  const current = new AsyncLocalStorage<Timings>();
  app.addHook("onClose", async () => current.disable());
  const requests = new WeakMap<FastifyRequest, Timings>();
  app.addHook("onRequest", (req, reply, done) => {
    reply.header("X-Request-Id", req.id);
    if (!threshold) return done();
    const timings = { count: 0, total: 0, max: 0, sql: "" };
    requests.set(req, timings);
    current.run(timings, done);
  });
  app.addHook("onResponse", async (req, reply) => {
    const t = requests.get(req);
    if (!t || t.total < threshold) return;
    console.warn(
      JSON.stringify({
        event: "slow_database",
        ...context(req, reply.statusCode, reply.elapsedTime),
        queryCount: t.count,
        databaseMs: Math.round(t.total),
        slowestMs: Math.round(t.max),
        query: statement(t.sql),
      }),
    );
  });
  function instrument(query: Query): Query {
    return async <T>(sql: string, params?: unknown[]) => {
      const t = current.getStore();
      const start = t ? performance.now() : 0;
      try {
        return await query<T>(sql, params);
      } catch (error) {
        if (error instanceof Error) failed.set(error, statement(sql));
        throw error;
      } finally {
        if (t) {
          const elapsed = performance.now() - start;
          t.count++;
          t.total += elapsed;
          if (elapsed > t.max) {
            t.max = elapsed;
            t.sql = sql;
          }
        }
      }
    };
  }
  return {
    query: instrument((sql, params) => db.query(sql, params)),
    transaction: (fn) => db.transaction((q) => fn(instrument(q))),
    close: () => db.close(),
  };
}
