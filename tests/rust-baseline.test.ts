import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { z } from "zod";
import { addonFilters, connection, directLayout } from "../core/connections.ts";
import { sections } from "../core/customization.ts";
import { serverVersion } from "../core/releases.ts";
import { scheduleRule } from "../core/schedule.ts";
import { portable } from "../core/sync.ts";
import { migrations } from "../packages/database/schema.ts";
import { testApp } from "./rust-installation.ts";

test("beta 4 HTTP surface remains reproducible for the Rust port", async (t) => {
  const { app } = await testApp(t);
  const reference = JSON.parse(
    await readFile(new URL("../server/src/openapi.json", import.meta.url), "utf8"),
  );
  assert.equal(Object.keys(reference.paths).length, 145);
  assert.equal(
    Object.values(reference.paths as Record<string, object>).flatMap(Object.keys).length,
    174,
  );
  reference.info.version = serverVersion;
  assert.deepEqual((await app.inject({ url: "/api/openapi.json" })).json(), reference);
});

test("each Rust migration preserves the corresponding beta 4 SQL", async () => {
  assert.equal(migrations.length, 51);
  for (const [i, sql] of migrations.entries()) {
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
