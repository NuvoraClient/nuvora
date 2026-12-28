import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { connect } from "../packages/database/index.ts";
import { migrations } from "../packages/database/schema.ts";
import { createApp } from "../server/app.ts";
import { token } from "../server/security.ts";

test("beta 4 HTTP surface remains reproducible for the Rust port", async (t) => {
  const db = await connect();
  const app = await createApp(db, { key: token() });
  t.after(() => app.close());
  await app.ready();
  const reference = JSON.parse(
    await readFile(new URL("fixtures/beta4/openapi.json", import.meta.url), "utf8"),
  );
  assert.equal(Object.keys(reference.paths).length, 145);
  assert.equal(
    Object.values(reference.paths as Record<string, object>).flatMap(Object.keys).length,
    174,
  );
  assert.deepEqual((await app.inject("/api/openapi.json")).json(), reference);
});

test("each Rust migration preserves the corresponding beta 4 SQL", async () => {
  assert.equal(migrations.length, 51);
  for (const [i, sql] of migrations.entries()) {
    const name = String(i + 1).padStart(3, "0");
    const file = new URL(`../packages/database/migrations/${name}.sql`, import.meta.url);
    assert.equal((await readFile(file, "utf8")).trimEnd(), sql.trimEnd(), name);
  }
});
