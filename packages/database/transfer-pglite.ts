import { cp, lstat, mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { PGlite } from "@electric-sql/pglite";
import { pgDump } from "@electric-sql/pglite-tools/pg_dump";
import pg from "pg";
import { migrations, postgresMigrations } from "./schema.ts";

// Only use a trusted, stopped Nuvora installation. The database and its dump
// are as sensitive as the media key. Never write an intermediate SQL file.
export async function transfer(home: string, url: string) {
  const source = join(home, "database");
  if (!(await lstat(source)).isDirectory() || !(await lstat(join(source, "PG_VERSION"))).isFile())
    throw Error("Missing embedded database");
  const key = (await readFile(join(home, "media.key"), "utf8")).trim();
  if (!/^[a-f0-9]{64}$/i.test(key) || key !== process.env.NUVORA_MEDIA_KEY)
    throw Error("Set NUVORA_MEDIA_KEY to the original media.key");
  const client = new pg.Client({ connectionString: url });
  await client.connect();
  try {
    await client.query("BEGIN");
    await client.query("SELECT pg_advisory_xact_lock(779319)");
    if (
      (
        await client.query(
          "SELECT 1 FROM pg_class WHERE relnamespace='public'::regnamespace LIMIT 1",
        )
      ).rowCount
    )
      throw Error("Destination must be empty");
    const dir = await mkdtemp(join(tmpdir(), "nuvora-transfer-"));
    try {
      const copy = join(dir, "database");
      await cp(source, copy, {
        recursive: true,
        filter: async (p) => {
          if ((await lstat(p)).isSymbolicLink()) throw Error("Unexpected link");
          return true;
        },
      });
      const pg = new PGlite(copy);
      try {
        const applied = (
          await pg.query<{ version: number }>("SELECT version FROM migrations ORDER BY version")
        ).rows;
        if (
          !applied.length ||
          applied.length > migrations.length ||
          applied.some(({ version }, i) => version !== i + 1)
        )
          throw Error("Unsupported schema");
        await pg.exec("BEGIN");
        for (const [index, sql] of migrations.entries()) {
          await client.query(sql);
          if (index < applied.length) continue;
          await pg.exec(sql);
          await pg.query("INSERT INTO migrations VALUES ($1)", [index + 1]);
        }
        await pg.exec("COMMIT");
        await client.query("CREATE TABLE migrations(version integer primary key)");
        await client.query("DELETE FROM server_settings");
        const dump = await pgDump({
          pg,
          args: ["--data-only", "--schema=public", "--no-owner", "--no-privileges"],
        });
        await client.query(await dump.text());
        await client.query("SET LOCAL search_path TO public");
        const inventory =
          "SELECT relname,relkind FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','S') ORDER BY relname";
        const relations = (await client.query(inventory)).rows;
        if (JSON.stringify(relations) !== JSON.stringify((await pg.query(inventory)).rows))
          throw Error("Unexpected relations");
        for (const { relname, relkind } of relations) {
          if (!/^[a-z0-9_]+$/.test(relname)) throw Error("Unexpected relation");
          const fields = relkind === "S" ? "last_value::text,is_called" : "count(*)::text";
          const check = `SELECT ${fields} FROM public."${relname}"`;
          const expected = await pg.query(check);
          if (JSON.stringify(expected.rows) !== JSON.stringify((await client.query(check)).rows))
            throw Error("Transfer validation failed");
        }
        // Compare the portable schema before adding PostgreSQL-only indexes and aggregates.
        for (const [i, script] of postgresMigrations.entries()) {
          if (i < migrations.length) continue;
          await client.query(script);
          await client.query("INSERT INTO migrations VALUES ($1)", [i + 1]);
        }
        // This transaction created the index. Make searches usable immediately
        // after the first startup, even before PostgreSQL runs autovacuum.
        const canClean = await client.query<{ allowed: boolean }>(
          "SELECT has_function_privilege('pg_catalog.gin_clean_pending_list(regclass)', 'EXECUTE') AS allowed",
        );
        if (canClean.rows[0]?.allowed)
          await client.query("SELECT pg_catalog.gin_clean_pending_list('library_text')");
        await client.query("ANALYZE media");
        await client.query("COMMIT");
        return relations.length;
      } finally {
        await pg.close();
      }
    } finally {
      await rm(dir, { recursive: true, force: true });
    }
  } finally {
    await client.end();
  }
}
if (import.meta.main) {
  const home = process.argv[2];
  const url = process.env.NUVORA_DATABASE_URL;
  if (!home || !url)
    throw Error(
      "Supply the stopped NUVORA_HOME as argument and an empty PostgreSQL destination via NUVORA_DATABASE_URL",
    );
  try {
    console.log("Validated tables and sequences", await transfer(home, url));
  } catch {
    console.error(
      "Transfer failed. Check the stopped source, original media key, available memory and empty destination.",
    );
    process.exitCode = 1;
  }
}
