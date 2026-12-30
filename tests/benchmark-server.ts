import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { connect } from "../packages/database/index.ts";
import { digest, token } from "./fixture-crypto.ts";
import { rustHTTP } from "./rust-http.ts";
import { disposable } from "./rust-process.ts";

// Start a real service on an isolated PostgreSQL fixture. Warm up with the same
// synthetic administrator for the library, guide, browse, sync and backup runs.
export async function benchmarkServer(origin?: string) {
  const db = await connect(undefined, disposable());
  const session = token();
  try {
    assert.deepEqual(await db.query("SELECT 1 FROM accounts LIMIT 1"), []);
    await db.query(
      "INSERT INTO accounts(username,password,admin) VALUES('benchmark','unused',true)",
    );
    await db.query("INSERT INTO profiles(id,name) VALUES(1,'Benchmark')");
    await db.query(
      "INSERT INTO profile_access(account,profile,settings,sources) VALUES(1,1,true,true)",
    );
    await db.query(
      "INSERT INTO sessions(account,profile,digest,expires,access_expires) VALUES(1,1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
      [digest(session)],
    );
    const headers = { cookie: "nuvora=" + session, "x-nuvora": "1" };
    const app = await rustHTTP(db, {
      NUVORA_SLOW_QUERY_MS: "0",
      ...(origin ? { NUVORA_ORIGIN: origin } : {}),
    });
    async function upload(body: AsyncIterable<Buffer>, path = "playlist") {
      const res = await fetch(app.base + "/api/" + path, {
        method: path === "playlist" ? "POST" : "PUT",
        headers: { ...headers, "content-type": "text/plain" },
        body,
        duplex: "half",
      } as unknown as RequestInit);
      assert.equal(res.status, 200);
      return res.json();
    }
    async function peakKiB() {
      assert.ok(app.pid);
      const status = await readFile(`/proc/${app.pid}/status`, "utf8");
      const peak = Number(status.match(/^VmHWM:\s+(\d+)\s+kB$/m)?.[1]);
      assert.ok(peak > 0);
      return peak;
    }
    return { app, db, headers, session, upload, peakKiB };
  } catch (err) {
    await db.close();
    throw err;
  }
}
