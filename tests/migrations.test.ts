import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";
import { connect } from "../packages/database/index.ts";
import { migrations } from "../packages/database/schema.ts";

test("upgrading a v1 database retains media progress and assigns existing sessions device IDs", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "nuvora-v1-"));
  t.after(() => rm(root, { recursive: true, force: true }));
  const path = join(root, "db");
  const old = new PGlite(path);
  try {
    await old.exec(`CREATE TABLE migrations(version integer primary key);INSERT INTO migrations VALUES(1);
 ${migrations[0]}
 INSERT INTO accounts(username,password,admin) VALUES('test','synthetic',true);
 INSERT INTO sessions VALUES('one',1,now()),('two',1,now());
 INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,seconds)
 VALUES(1,'fp','synthetic','test','vod','','',42);`);
  } finally {
    await old.close();
  }
  await assert.rejects(connect(path, undefined, "existing"), /Database upgrade required/);
  const db = await connect(path);
  try {
    assert.deepEqual(
      await db.query(
        "SELECT p.name,p.display_position,m.seconds FROM playlists p JOIN playlist_items i ON i.playlist=p.id JOIN media m ON m.id=i.media WHERE m.visible",
      ),
      [{ name: "Imported files", display_position: null, seconds: 42 }],
    );
    assert.deepEqual(
      await db.query(
        "SELECT seconds,completed,progress_updated,duration,channel_position FROM media",
      ),
      [
        {
          seconds: 42,
          completed: false,
          progress_updated: null,
          duration: null,
          channel_position: null,
        },
      ],
    );
    assert.deepEqual(await db.query("SELECT count(DISTINCT id)::int AS total FROM sessions"), [
      { total: 2 },
    ]);
    assert.deepEqual(
      await db.query(
        "SELECT count(*)::int AS legacy FROM sessions WHERE access_expires=expires AND refresh_digest IS NULL AND preference_key IS NULL AND name IS NULL",
      ),
      [{ legacy: 2 }],
    );
    await db.query("INSERT INTO accounts(username,password) VALUES('new','synthetic')");
    assert.deepEqual(
      await db.query(
        "SELECT preferred_theme,appearance_group,device_limit,playback_limit FROM accounts ORDER BY id",
      ),
      [
        {
          preferred_theme: "dark",
          appearance_group: null,
          device_limit: null,
          playback_limit: null,
        },
        { preferred_theme: null, appearance_group: null, device_limit: null, playback_limit: null },
      ],
    );
    assert.deepEqual(await db.query("SELECT * FROM channel_logos"), []);
    assert.deepEqual(await db.query("SELECT logo FROM playlist_items"), [{ logo: null }]);
    assert.deepEqual(await db.query("SELECT * FROM playbacks"), []);
    assert.deepEqual(await db.query("SELECT * FROM appearance_templates"), []);
    assert.deepEqual(await db.query("SELECT * FROM channel_groups"), []);
    await db.query("INSERT INTO channel_groups(owner,name) VALUES(1,'Personal')");
    await db.query(
      "INSERT INTO media(owner,fingerprint,address,title,kind,category,provider) VALUES(1,'tv','synthetic','test','live','News','')",
    );
    await db.query("INSERT INTO channel_group_members(group_id,media) VALUES(1,2)");
    assert.deepEqual(
      await db.query("SELECT channel_name,channel_number,channel_version FROM media WHERE id=1"),
      [{ channel_name: null, channel_number: null, channel_version: 0 }],
    );
    await db.query(
      "UPDATE media SET live_watched=1,channel_name='Weekend',channel_number=718,channel_version=1 WHERE id=2",
    );
    await db.query(
      "INSERT INTO hidden_channels(owner,media,name) VALUES(1,2,'718 · Weekend'),(1,NULL,'')",
    );
    await db.query("UPDATE playlists SET display_position=1");
  } finally {
    await db.close();
  }
  const reopened = await connect(path);
  try {
    assert.deepEqual(await reopened.query("SELECT display_position FROM playlists"), [
      { display_position: 1 },
    ]);
    assert.deepEqual(
      await reopened.query(
        "SELECT g.name,g.revision,m.category,m.title,m.channel_name,m.channel_number,m.channel_version FROM channel_groups g JOIN channel_group_members c ON c.group_id=g.id JOIN media m ON m.id=c.media",
      ),
      [
        {
          name: "Personal",
          revision: 1,
          category: "News",
          title: "test",
          channel_name: "Weekend",
          channel_number: 718,
          channel_version: 1,
        },
      ],
    );
    assert.deepEqual(await reopened.query("SELECT media,name FROM hidden_channels ORDER BY id"), [
      { media: 2, name: "718 · Weekend" },
      { media: null, name: "" },
    ]);
    assert.deepEqual(await reopened.query("SELECT id FROM media WHERE live_watched IS NOT NULL"), [
      { id: 2 },
    ]);
    await reopened.query("INSERT INTO migrations VALUES (999)");
  } finally {
    await reopened.close();
  }
  await assert.rejects(connect(path), /Unsupported database version/);
});
