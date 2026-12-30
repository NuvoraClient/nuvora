import { PGlite } from "@electric-sql/pglite";
import pg from "pg";
import { migrations as legacy, postgresMigrations } from "./schema.ts";

export type Query = <T>(sql: string, params?: unknown[]) => Promise<T[]>;
export interface Database {
  query: Query;
  transaction: <T>(fn: (q: Query) => Promise<T>) => Promise<T>;
  close: () => Promise<void>;
}

function postgres(url: string): Database {
  const pool = new pg.Pool({ connectionString: url, max: 8 });
  return {
    query: async (sql, params) => (await pool.query(sql, params)).rows,
    async transaction(fn) {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const result = await fn(async (sql, params) => (await client.query(sql, params)).rows);
        await client.query("COMMIT");
        return result;
      } catch (error) {
        await client.query("ROLLBACK");
        throw error;
      } finally {
        client.release();
      }
    },
    close: () => pool.end(),
  };
}

function embedded(path?: string): Database {
  const db = new PGlite(path);
  return {
    query: async <T>(sql: string, params?: unknown[]) => (await db.query<T>(sql, params)).rows,
    transaction: (fn) =>
      db.transaction((tx) =>
        fn(async <T>(sql: string, params?: unknown[]) => (await tx.query<T>(sql, params)).rows),
      ),
    close: () => db.close(),
  };
}

export async function connect(
  path?: string,
  url?: string,
  mode: "migrate" | "existing" = "migrate",
) {
  const migrations = url ? postgresMigrations : legacy;
  const db = url ? postgres(url) : embedded(path);
  try {
    await db.transaction(async (q) => {
      await q("SELECT pg_advisory_xact_lock(779319)");
      if (mode === "migrate")
        await q("CREATE TABLE IF NOT EXISTS migrations (version integer primary key)");
      const applied = await q<{ version: number }>(
        "SELECT version FROM migrations ORDER BY version",
      );
      if (applied.length > migrations.length || applied.some((row, i) => row.version !== i + 1))
        throw Error("Unsupported database version");
      if (mode === "existing" && applied.length !== migrations.length)
        throw Error("Database upgrade required");
      for (const [index, sql] of migrations.entries()) {
        if (index < applied.length) continue;
        // Anonymous blocks contain internal semicolons and run as a single statement.
        const statements = url || sql.startsWith("DO ") ? [sql] : sql.split(";");
        for (const statement of statements) if (statement.trim()) await q(statement);
        await q("INSERT INTO migrations VALUES ($1)", [index + 1]);
      }
    });
    return db;
  } catch (err) {
    await db.close();
    throw err;
  }
}
