import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { permittedAddress } from "../packages/providers/transport.ts";
import { digest, token, vault } from "./fixture-crypto.ts";
import { testApp } from "./rust-installation.ts";

test("upgrades preserve local IDs and resume only due managed sources when schedules are off", async (t) => {
  const { app, db, key } = await testApp(t);
  const crypt = vault(key);
  await db.query("INSERT INTO profiles(id,name) VALUES (1,'Local')");
  await db.query("INSERT INTO playlists(owner,name,parts) VALUES(1,'Named',2)");
  for (const title of ["First", "Favorite"]) {
    const address = "https://media.invalid/movie/" + title + ".mp4";
    await db.query(
      "INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,favorite) VALUES(1,$1,$2,$3,'vod','Local','',$4)",
      [digest("1|" + address), crypt.seal(address), title, title === "Favorite"],
    );
  }
  await db.query(
    "INSERT INTO playlist_items(playlist,media,title,kind,category,provider) SELECT 1,id,title,kind,category,provider FROM media",
  );
  await db.query(
    "INSERT INTO lineup SELECT playlist,media,kind,'n:Local',category FROM playlist_items",
  );
  const host = Object.values(networkInterfaces())
    .flat()
    .find(
      (x) =>
        x?.family === "IPv4" &&
        !x.internal &&
        permittedAddress(x.address, true) &&
        !permittedAddress(x.address, false),
    )?.address;
  const cookie = token();
  await db.query("INSERT INTO accounts(username,password,admin) VALUES('owner','unused',true)");
  await db.query(
    "INSERT INTO profile_access(account,profile,settings,sources) VALUES(1,1,true,true)",
  );
  await db.query(
    "INSERT INTO sessions(account,profile,digest,expires,access_expires) VALUES(1,1,$1,now()+interval '1 hour',now()+interval '15 minutes')",
    [digest(cookie)],
  );
  let requests = 0;
  let offline = true;
  if (host) {
    const fixture = createServer(async (req, res) => {
      if (req.socket.remoteAddress !== host || req.url !== "/managed")
        return res.writeHead(403).end();
      requests++;
      if (offline) return res.writeHead(503).end();
      await delay(300);
      res.end("#EXTM3U\n#EXTINF:60,Film (2025)\nhttps://media.invalid/movie/managed.mp4\n");
    });
    fixture.listen(0, host);
    await once(fixture, "listening");
    t.after(() => {
      fixture.close();
      fixture.closeAllConnections();
    });
    const socket = fixture.address();
    assert.ok(socket && typeof socket !== "string");
    const secret = crypt.seal(
      JSON.stringify({ url: "http://" + host + ":" + socket.port + "/managed" }),
    );
    for (const mode of ["api", "direct", "api"]) {
      await db.query(
        "INSERT INTO connections(label,kind,secret,mode,expose,lan,parts,hours,guide_hours) VALUES('Fixture','m3u',$1,$2,true,true,2,0,0)",
        [secret, mode],
      );
    }
    await db.query("INSERT INTO profile_connections(profile,connection) VALUES(1,1),(1,2)");
  } else
    t.diagnostic("No private interface for provider requests. Checking local conversion only.");
  // Simulate the next version, keeping the installation and key.
  await db.query("UPDATE catalog_releases SET version='previous'");
  const states = () =>
    db.query<{ state: string; attempts: number }>(
      "SELECT state,attempts FROM catalog_jobs ORDER BY id",
    );
  const settled = async (attempts = 1) => {
    for (let n = 0; n < 200; n++) {
      const jobs = await states();
      if (
        jobs[0]?.attempts === attempts &&
        !jobs.some((j) => ["running", "queued"].includes(j.state))
      )
        return jobs;
      await delay(50);
    }
    assert.fail("Upgrade jobs did not settle");
  };
  await app.restart();
  const done = { state: "done", attempts: 1 };
  assert.deepEqual(await settled(), host ? [{ state: "retry", attempts: 1 }, done] : [done]);
  assert.deepEqual(await db.query("SELECT id,title FROM catalog_available WHERE playlist=1"), [
    { id: 1, title: "First" },
  ]);
  assert.deepEqual(await db.query("SELECT id,title FROM media WHERE favorite"), [
    { id: 2, title: "Favorite" },
  ]);
  if (!host) return;
  assert.equal(requests, 1);
  for (const [index, minutes] of [5, 30, 120].entries()) {
    const [retry] = await db.query<{ minutes: number }>(
      "SELECT round(extract(epoch from due-now())/60)::int minutes FROM catalog_jobs WHERE state='retry'",
    );
    assert.equal(retry?.minutes, minutes);
    await app.restart();
    assert.equal(requests, index + 1);
    offline = minutes !== 120;
    await db.query("UPDATE catalog_jobs SET due=now() WHERE state='retry'");
    await app.restart();
    if (!offline) {
      // A simultaneous manual refresh joins the due upgrade instead of
      // starting a second provider request.
      const result = await app.inject({
        url: "/api/admin/connections/1/refresh",
        method: "POST",
        headers: { cookie: "nuvora=" + cookie, "x-nuvora": "1" },
        payload: {},
      });
      assert.equal(result.statusCode, 200, result.body);
    }
    await settled(index + 2);
  }
  assert.deepEqual(await states(), [{ state: "done", attempts: 4 }, done]);
  assert.equal(requests, 4);
  await app.restart();
  await delay(150);
  assert.equal(requests, 4);
  assert.deepEqual(await db.query("SELECT hours,guide_hours FROM connections WHERE id=1"), [
    { hours: 0, guide_hours: 0 },
  ]);
});
