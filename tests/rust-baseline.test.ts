import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { z } from "zod";
import { addonFilters, connection, directLayout } from "../core/connections.ts";
import { sections } from "../core/customization.ts";
import { serverVersion } from "../core/releases.ts";
import { scheduleRule } from "../core/schedule.ts";
import { portable } from "../core/sync.ts";
import { migrations, postgresMigrations } from "../packages/database/schema.ts";
import { testApp } from "./rust-installation.ts";

test("Rust serves the beta 4 surface plus the authenticated catalog matching operation", async (t) => {
  const { app } = await testApp(t);
  const reference = JSON.parse(
    await readFile(new URL("../server/src/openapi.json", import.meta.url), "utf8"),
  );
  assert.equal(Object.keys(reference.paths).length, 146);
  assert.equal(
    Object.values(reference.paths as Record<string, object>).flatMap(Object.keys).length,
    175,
  );
  reference.info.version = serverVersion;
  assert.deepEqual((await app.inject({ url: "/api/openapi.json" })).json(), reference);
});

test("each Rust migration preserves the corresponding beta 4 SQL", async () => {
  assert.equal(migrations.length, 51);
  assert.equal(postgresMigrations.length, 52);
  for (const [i, sql] of postgresMigrations.entries()) {
    const name = String(i + 1).padStart(3, "0");
    const file = new URL(`../packages/database/migrations/${name}.sql`, import.meta.url);
    assert.equal((await readFile(file, "utf8")).trimEnd(), sql.trimEnd(), name);
  }
});
test("Rust portable settings match the beta 4 validation schema", async () => {
  const file = new URL("../core/rust/portable.json", import.meta.url);
  assert.deepEqual(JSON.parse(await readFile(file, "utf8")), {
    rules: z.toJSONSchema(z.strictObject(portable)).properties,
    sections,
    schedule: z.toJSONSchema(scheduleRule),
  });
});
test("Rust provider input contracts match the reference", async () => {
  const file = new URL("../packages/providers/rust/contract.json", import.meta.url);
  const model = connection.extend({ plexSelection: z.string().min(1).max(8192).optional() });
  assert.deepEqual(JSON.parse(await readFile(file, "utf8")), {
    connection: z.toJSONSchema(model, { io: "input" }),
    layout: z.toJSONSchema(directLayout),
    filters: z.toJSONSchema(addonFilters),
  });
});
