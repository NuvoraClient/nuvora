import assert from "node:assert/strict";
import pg from "pg";
import { postgresMigrations as migrations } from "../packages/database/schema.ts";
import { digest, token, vault } from "./fixture-crypto.ts";
import { disposable, rustProcess } from "./rust-process.ts";

// Advance the reference schema one step at a time. Upgrade a separate copy
// with the Rust binary at every boundary, including the current version.
const url = disposable();
const key = process.env.NUVORA_MEDIA_KEY;
assert.ok(key);
const address = "https://media.invalid/movie/fixture.mp4";
const cookie = token();
const admin = new pg.Client({ connectionString: url });
await admin.connect();
const seed = new URL(url);
seed.pathname = "/nuvora_seed";
const copy = new URL(url);
copy.pathname = "/nuvora_copy";
try {
  await admin.query("CREATE DATABASE nuvora_seed");
  for (const [index, sql] of migrations.entries()) {
    const old = new pg.Client({ connectionString: seed.href });
    await old.connect();
    try {
      if (index === 0) await old.query("CREATE TABLE migrations(version int PRIMARY KEY)");
      await old.query(sql);
      await old.query("INSERT INTO migrations VALUES($1)", [index + 1]);
      if (index === 0) {
        await old.query(
          "INSERT INTO accounts(username,password,admin) VALUES('viewer','synthetic',true)",
        );
        await old.query("INSERT INTO sessions VALUES($1,1,now()+interval '1 hour')", [
          digest(cookie),
        ]);
        await old.query(
          "INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,seconds,favorite) VALUES(1,$1,$2,'Legacy','vod','','',42,true)",
          [digest(address), vault(key).seal(address)],
        );
      }
    } finally {
      await old.end();
    }
    await admin.query("CREATE DATABASE nuvora_copy TEMPLATE nuvora_seed");
    const rust = await rustProcess(process.cwd(), { NUVORA_DATABASE_URL: copy.href });
    const current = new pg.Client({ connectionString: copy.href });
    try {
      await current.connect();
      const ledger = await current.query("SELECT version FROM migrations ORDER BY version");
      assert.deepEqual(
        ledger.rows.map((r) => r.version),
        migrations.map((_, i) => i + 1),
      );
      const headers = { cookie: "nuvora=" + cookie, "x-nuvora": "1" };
      const home = await fetch(rust.base + "/api/library", { headers });
      assert.equal(home.status, 200);
      const { items } = await home.json();
      assert.equal(items.length, 1);
      assert.equal(items[0].title, "Legacy");
      assert.equal(items[0].seconds, 42);
      assert.equal(items[0].favorite, true);
      const play = await fetch(rust.base + "/api/media/1/playback", { headers, method: "POST" });
      assert.equal(play.status, 201);
      assert.equal((await play.json()).url, address);
      assert.deepEqual(
        (await current.query("SELECT account,profile,settings,sources FROM profile_access")).rows,
        [{ account: 1, profile: 1, settings: true, sources: true }],
      );
    } finally {
      await current.end();
      await rust.close();
    }
    await admin.query("DROP DATABASE nuvora_copy");
  }
  // An updater can stop the process as soon as it reports readiness.
  // Do not perform a request or add a delay before sending SIGTERM.
  for (let attempt = 0; attempt < 10; attempt++) {
    const ready = await rustProcess(process.cwd(), { NUVORA_DATABASE_URL: seed.href });
    await ready.close();
  }
  console.log(
    "Rust preserved grants, sessions, progress and encrypted playback at all " +
      migrations.length +
      " PostgreSQL upgrade boundaries",
  );
} finally {
  await admin.end();
}
