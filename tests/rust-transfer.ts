import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { connect, type Database } from "../packages/database/index.ts";
import { transfer } from "../packages/database/transfer-pglite.ts";
import { hash, matches, token, vault } from "./fixture-crypto.ts";

const dir = process.env.NUVORA_HOME;
const url = process.env.NUVORA_TEST_DATABASE_URL;
const key = process.env.NUVORA_MEDIA_KEY;
if (
  !dir ||
  !key ||
  !url ||
  url !== process.env.NUVORA_DATABASE_URL ||
  new URL(url).pathname !== "/nuvora_test" ||
  new URL(url).hostname !== "127.0.0.1"
)
  throw Error("Use rust-postgres.sh");
const path = join(dir, "database");
const password = token();
const fixture = "https://media.invalid/clip.mp4";
await writeFile(join(dir, "media.key"), key, { flag: "wx", mode: 0o600 });
const original = await connect(path);
await original.query("INSERT INTO accounts(username,password,admin) VALUES('owner',$1,true)", [
  await hash(password),
]);
await original.query("INSERT INTO profiles(id,name,created_for) VALUES (1,'owner',1)");
await original.query("INSERT INTO profile_access VALUES(1,1,true,true)");
await original.query(
  "INSERT INTO media(owner,fingerprint,address,title,kind,category,provider) VALUES(1,'synthetic',$1,'A film','vod','','')",
  [vault(key).seal(fixture)],
);
await original.close();
assert.ok((await transfer(dir, url)) > 20);
await assert.rejects(transfer(dir, url), /empty/);
for (const destination of [true, false]) {
  const db: Database = destination
    ? await connect(undefined, url, "existing")
    : await connect(path, undefined, "existing");
  try {
    if (destination) {
      assert.deepEqual(
        await db.query("SELECT gin_clean_pending_list('library_text')::int AS pages"),
        [{ pages: 0 }],
      );
    }
    const [row] = await db.query<{ address: string; password: string }>(
      "SELECT address,password FROM media CROSS JOIN accounts",
    );
    assert.ok(row);
    assert.ok(await matches(password, row.password));
    assert.equal(vault(key).open(row.address), fixture);
    assert.equal(
      (await db.query<{ id: number }>("SELECT nextval('accounts_id_seq')::int AS id"))[0]?.id,
      2,
    );
  } finally {
    await db.close();
  }
}
console.log("PGlite copy, password, encrypted media, sequences and destination protection passed");
