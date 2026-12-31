import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import { networkInterfaces } from "node:os";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { gzipSync } from "node:zlib";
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
  const headers = { cookie: "nuvora=" + cookie, "x-nuvora": "1" };
  const paths = ["saved", "playing", "unused"].map(
    (s) => "https://media.invalid/movie/" + s + ".mp4",
  );
  const catalog =
    "#EXTM3U\n" +
    paths.map((path, i) => "#EXTINF:60,New " + i + " (2025)\n" + path + "\n").join("");
  const release = Promise.withResolvers<void>();
  if (host) {
    const fixture = createServer(async (req, res) => {
      if (req.socket.remoteAddress !== host || req.url !== "/managed")
        return res.writeHead(403).end();
      requests++;
      if (requests === 2) {
        res.setHeader("content-encoding", "gzip");
        return res.end(gzipSync(catalog).subarray(0, -5));
      }
      // This is a complete feed, but the currently playing stream is gone.
      if (requests === 3) return res.end("#EXTM3U\n#EXTINF:60,New 0 (2025)\n" + paths[0] + "\n");
      if (offline) return res.writeHead(503).end();
      await release.promise;
      res.end(catalog);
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
    await db.query("INSERT INTO playlists(owner,name,parts,connection) VALUES(1,'Legacy',2,1)");
    for (const path of paths) {
      await db.query(
        "INSERT INTO media(owner,fingerprint,address,title,kind,category,provider) VALUES (1,$1,$2,'Old','vod','Films','')",
        [digest("1|1|" + path), crypt.seal(path)],
      );
    }
    await db.query(
      "INSERT INTO playlist_items(playlist,media,title,kind,category,provider) SELECT 2,id,title,kind,category,provider FROM media WHERE id>=3",
    );
    await db.query(
      "INSERT INTO lineup SELECT playlist,media,kind,'n:Films',category FROM playlist_items WHERE playlist=2",
    );
    // Keep the old rows on disk until the reader assertions and restart.
    await db.query(
      "CREATE FUNCTION delay_cleanup() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Cleanup paused'; END $$",
    );
    await db.query(
      "CREATE TRIGGER pause_cleanup BEFORE DELETE ON catalog_retired FOR EACH ROW EXECUTE FUNCTION delay_cleanup()",
    );
  } else
    t.diagnostic("No private interface for provider requests. Checking local conversion only.");
  // A crash before publication can leave a committed, unattached table.
  await db.query("INSERT INTO catalog_builds VALUES (1234567)");
  await db.query("CREATE TABLE catalog_part_1234567 (LIKE catalog_entries)");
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
  assert.deepEqual(await db.query("SELECT to_regclass('catalog_part_1234567') AS leftover"), [
    { leftover: null },
  ]);
  if (!host) return;
  assert.equal(requests, 1);
  for (const [index, minutes] of [5, 30, 120].entries()) {
    assert.deepEqual(await db.query("SELECT title FROM current_media WHERE id=5"), [
      { title: "Old" },
    ]);
    const [retry] = await db.query<{ minutes: number }>(
      "SELECT round(extract(epoch from due-now())/60)::int minutes FROM catalog_jobs WHERE state='retry'",
    );
    assert.equal(retry?.minutes, minutes);
    await app.restart();
    assert.equal(requests, index + 1);
    const disappearing =
      minutes === 30
        ? await app.inject({ url: "/api/media/5/playback", method: "POST", headers, payload: {} })
        : null;
    if (disappearing) assert.equal(disappearing.statusCode, 201, disappearing.body);
    offline = minutes !== 120;
    await db.query("UPDATE catalog_jobs SET due=now() WHERE state='retry'");
    await app.restart();
    if (!offline) {
      for (let n = 0; n < 200 && requests < 4; n++) await delay(50);
      assert.equal(requests, 4);
      try {
        await db.transaction(async (q) => {
          // A generation under construction takes this same foreign key lock.
          await q("SELECT id FROM connections WHERE id=1 FOR KEY SHARE");
          for (const [url, payload] of [
            ["3/favorite", { favorite: true }],
            ["3/progress", { seconds: 12, revision: 0 }],
            ["4/playback", {}],
          ] as const) {
            const playback = url.endsWith("playback");
            const response = await Promise.race([
              app.inject({
                url: "/api/media/" + url,
                headers,
                method: playback ? "POST" : "PUT",
                payload,
              }),
              delay(3000, undefined, { ref: false }).then(() =>
                assert.fail("An index build stalled playback"),
              ),
            ]);
            assert.equal(response.statusCode, playback ? 201 : 200, response.body);
          }
        });
      } finally {
        release.resolve();
      }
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
    if (disappearing) {
      assert.deepEqual(await db.query("SELECT media FROM playbacks WHERE media=5"), [{ media: 5 }]);
      assert.deepEqual(await db.query("SELECT generation FROM playlists WHERE id=2"), [
        { generation: null },
      ]);
      const stopped = await app.inject({
        url: "/api/playback/" + disappearing.json().playbackId,
        method: "DELETE",
        headers,
      });
      assert.equal(stopped.statusCode, 204);
    }
  }
  assert.deepEqual(await states(), [{ state: "done", attempts: 4 }, done]);
  assert.equal(requests, 4);
  assert.deepEqual(await db.query("SELECT favorite,seconds FROM current_media WHERE id=3"), [
    { favorite: true, seconds: 12 },
  ]);
  assert.deepEqual(await db.query("SELECT media FROM playbacks WHERE media=4 AND expires>now()"), [
    { media: 4 },
  ]);
  assert.deepEqual(await db.query("SELECT entries FROM catalog_retired"), [{ entries: 1 }]);
  assert.deepEqual(await db.query("SELECT id FROM media WHERE id=5"), [{ id: 5 }]);
  assert.equal((await app.inject({ url: "/api/media/5", headers })).statusCode, 404);
  assert.deepEqual(await db.query("SELECT title FROM catalog_available WHERE playlist=2"), [
    { title: "New 2 (2025)" },
  ]);
  await app.restart();
  await db.query("DROP TRIGGER pause_cleanup ON catalog_retired");
  for (let n = 0; n < 200 && (await db.query("SELECT 1 FROM catalog_retired")).length; n++)
    await delay(50);
  assert.deepEqual(await db.query("SELECT id FROM media WHERE id=5"), []);
  assert.deepEqual(await db.query("SELECT id FROM current_media WHERE id>=3 ORDER BY id"), [
    { id: 3 },
    { id: 4 },
  ]);
  assert.equal(requests, 4);
  assert.deepEqual(await db.query("SELECT hours,guide_hours FROM connections WHERE id=1"), [
    { hours: 0, guide_hours: 0 },
  ]);
});
