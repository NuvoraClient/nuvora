import assert from "node:assert/strict";
import { readdir } from "node:fs/promises";
import { request } from "node:http";
import { join } from "node:path";
import test from "node:test";
import { setTimeout as pause } from "node:timers/promises";
import { archiveKey, decodeArchive, encodeArchive, token, vault } from "./fixture-crypto.ts";
import { rustInstallation as installation } from "./rust-installation.ts";

test("owner backups exclude secrets by default, restore encrypted sources and roll back failed imports", async (t) => {
  const { api, db, key, base } = await installation(t);
  const admin = { username: "Owner", password: token() },
    member = { username: "Guest", password: token() };
  await api("", "setup", admin, 201);
  const owner = await api("", "login", admin);
  await api(owner, "users", { ...member, newProfile: {} }, 201);
  const guest = await api("", "login", member);
  const url = "https://example.invalid/private-token/movie.mp4";
  await api(guest, "playlist", "#EXTM3U\n#EXTINF:300,Movie\n" + url);
  const guest2 = await api("", "login", member);
  const [media] = await db.query<{ id: number }>("SELECT id FROM media");
  const [list] = await db.query<{ id: number }>("SELECT id FROM playlists");
  const playlist = list?.id;
  const lease = { playlist, kind: "guide", action: "claim", hours: 1 };
  assert.equal((await api(guest, "sync/lease", lease)).granted, true);
  assert.equal((await api(guest2, "sync/lease", lease)).granted, false);
  await api(guest, "sync/lease", { ...lease, action: "done" });
  const blocked = await api(guest2, "sync/lease", lease);
  assert.equal(blocked.granted, false);
  assert.ok(blocked.updated > 0);
  // A second device waking up late cannot repeat a finished clock slot.
  await db.query("UPDATE refresh_leases SET updated=now()-interval '2 hours' WHERE playlist=$1", [
    playlist,
  ]);
  const late = await api(guest2, "sync/lease", { ...lease, scheduled: blocked.updated - 3 * 3600 });
  assert.equal(late.granted, false);
  assert.equal(
    (await api(guest2, "sync/lease", { ...lease, scheduled: blocked.updated - 3600 })).granted,
    true,
  );
  await api(guest2, "sync/lease", { ...lease, action: "done" });
  const epoch = (await api(guest, "sync/snapshot")).epoch;
  const push = (revision: number, seconds: number) =>
    api(guest, "sync/push", {
      epoch,
      edits: [
        {
          name: "progress:" + media?.id,
          value: { revision, seconds, watched: false },
          base: 0,
          id: crypto.randomUUID(),
        },
      ],
    });
  assert.equal((await push(0, 40)).results[0].status, "ok");
  assert.equal((await push(1, 0)).results[0].status, "ok");
  assert.equal((await push(0, 57)).results[0].status, "stale");
  assert.equal((await api(guest, "media/" + media?.id)).seconds, 0);
  await db.query("INSERT INTO appearance_groups(name,theme) VALUES('Family','light')");
  await db.query(
    "UPDATE profiles SET appearance_group=(SELECT id FROM appearance_groups) WHERE id IN (SELECT id FROM accounts WHERE NOT admin)",
  );
  await db.query(
    "INSERT INTO appearance_templates(name,mode,theme) VALUES('Night','preference','oled')",
  );
  await api(owner, "settings-templates", {
    action: "save",
    name: "Living room",
    settings: { hero: false },
  });
  await db.query("UPDATE appearance_groups SET preferences='{\"radius\":12}'");
  await db.query('UPDATE server_settings SET preferences=\'{"radius":6,"side":"Right"}\'');
  const initial = [
    { name: "audio", value: "en" },
    { name: "collection:" + crypto.randomUUID(), value: "Saved" },
    { name: "refresh:" + playlist, value: { playlist: 2, guide: 4 } },
    { name: "startChannel", value: { playlist, channel: media?.id, identity: "a".repeat(64) } },
    {
      name: "navigation",
      value: [
        { id: "home", page: "home", title: "Home" },
        { id: "guide", page: "group", title: "Sports", scope: { playlist, group: "Sports" } },
      ],
    },
  ];
  await api(guest, "sync/push", {
    epoch,
    edits: initial.map((e) => ({ ...e, id: crypto.randomUUID(), base: 0 })),
  });
  const [source] = await db.query<{ handle: string }>("SELECT handle FROM playlists");
  const endpoint = { url: "https://fixture.invalid/manifest.json", key: token() };
  const service = await api(owner, "admin/connections", {
    label: "Family",
    kind: "addon",
    profiles: [(await api(guest, "me")).profileId],
    endpoint,
  });
  const registration = { url: "https://tv.invalid/server/load.php", mac: "02:00:00:00:01:02" };
  const latest = { "x-nuvora-schedules": "4" };
  const refresh = { rules: ["*/10 8-18/2 * JAN,MAR MON-FRI", "0 11 * * SUN"], zone: "UTC" };
  const portal = await api(
    owner,
    "admin/connections",
    {
      label: "Portal",
      kind: "stalker",
      endpoint: registration,
      profiles: [(await api(guest, "me")).profileId],
      hours: 1,
      schedule: refresh,
    },
    200,
    "POST",
    latest,
  );
  const handheld = await api(owner, "admin/connections", {
    label: "Handheld",
    kind: "m3u",
    mode: "direct",
    expose: true,
    parts: 3,
    profiles: [(await api(guest, "me")).profileId],
    endpoint: { url: "https://private.invalid/list" },
  });
  const directPath = "connections/" + handheld.id;
  const ref = token();
  await api(
    guest,
    directPath + "/direct-layout",
    { revision: 1, layout: { selected: { vod: [] } } },
    200,
    "PUT",
  );
  await api(
    guest,
    directPath + "/direct-activity",
    { revision: 1, ref, position: 0, seconds: 73, completed: false },
    200,
    "PUT",
  );
  const config = {
    password: token(),
    secrets: false,
    sections: ["settings", "activity", "providers", "lists"],
  };
  await api(guest, "backups", undefined, 403);
  await api(guest, "backups", config, 403);
  await api(guest, "backups/restore", {}, 403);
  const { name } = await api(owner, "backups", config);
  const { file } = await api(owner, "backups/" + name);
  await api(guest, "backups/" + name, undefined, 403);
  await api(guest, "backups/" + name + "?download=1", undefined, 403);
  const attachment = await fetch(base + "/api/backups/" + name + "?download=1", {
    headers: { cookie: owner },
  });
  assert.equal(attachment.headers.get("content-disposition"), `attachment; filename="${name}"`);
  assert.equal(attachment.headers.get("content-type"), "application/octet-stream");
  assert.equal(await attachment.text(), file);
  const cleared = JSON.stringify(await decodeArchive(file, config.password));
  for (const forbidden of [
    endpoint.url,
    endpoint.key,
    "https://private.invalid/list",
    registration.mac,
    registration.url,
    url,
    member.password,
    config.password,
    "refresh_digest",
    "password",
  ])
    assert.ok(!cleared.includes(forbidden));
  await api(owner, "backups/preview", { file, password: token() }, 400);
  const details = {
    password: config.password,
    file: (
      await api(
        owner,
        "backups/" + (await api(owner, "backups", { ...config, secrets: true })).name,
      )
    ).file,
  };
  const decoded = await decodeArchive(details.file, config.password);
  assert.equal(decoded.version, 3);
  assert.equal(decoded.users?.length, 1);
  assert.ok(decoded.accounts.every((a) => !("tables" in a)));
  assert.ok(!JSON.stringify(decoded).includes(url));
  const preview = await api(owner, "backups/preview", details);
  assert.ok(!JSON.stringify(preview).includes('"record":'));
  assert.ok(preview.accounts[1].media >= 1);
  const restore = { ...details, sections: config.sections, replace: true, review: preview.review };
  await api(owner, "backups/restore", { ...restore, review: token() }, 409);
  await db.query("UPDATE profiles SET name='Other' WHERE name='guest'");
  await db.query("UPDATE server_settings SET default_theme='oled'");
  await api(owner, "backups/restore", restore, 409);
  assert.equal((await api(owner, "me")).defaultTheme, "oled");
  await db.query("UPDATE profiles SET name='guest' WHERE name='Other'");
  await db.query("UPDATE media SET favorite=true");
  await api(owner, "backups/restore", { ...restore, sections: ["not-valid"] }, 409);
  await db.query("DELETE FROM appearance_groups");
  await db.query("UPDATE appearance_templates SET theme='light'");
  await db.query("DELETE FROM settings_templates");
  await db.query("UPDATE server_settings SET preferences='{}'");
  await db.query("DELETE FROM sync_records");
  // The catalog is never cleared by a configuration restore.
  await db.query("DELETE FROM direct_activity");
  await db.query("DELETE FROM connections WHERE id IN ($1,$2,$3)", [
    service.id,
    portal.id,
    handheld.id,
  ]);
  const batch = {
    epoch,
    writer: crypto.randomUUID(),
    sequence: 1,
    edits: [{ name: "audio", value: "fr", id: crypto.randomUUID(), base: 0 }],
  };
  await api(guest, "sync/push", batch);
  const result = await api(owner, "backups/restore", restore);
  assert.deepEqual(await db.query("SELECT 1 FROM sync_writers"), []);
  await api(guest, "sync/push", batch, 409);
  const links = (await api(guest, "connections", undefined, 200, "GET", latest)).items;
  assert.equal(links.length, 3);
  const handset = "connections/" + links.find((row: { kind: string }) => row.kind === "m3u").id;
  assert.deepEqual((await api(guest, handset + "/direct", {})).layout, { selected: { vod: [] } });
  const checkpoint = (await api(guest, handset + "/direct-activity", { revision: 1 })).items[0];
  assert.equal(checkpoint.ref, ref);
  assert.equal(checkpoint.seconds, 73);
  assert.equal(links[1].kind, "stalker");
  assert.deepEqual(links[1].schedule, refresh);
  assert.deepEqual(
    await api(owner, "admin/connections/" + links[1].id + "/reveal", { password: admin.password }),
    registration,
  );
  assert.deepEqual(
    await api(owner, "admin/connections/" + links[0].id + "/reveal", { password: admin.password }),
    endpoint,
  );
  assert.ok(result.recovery);
  assert.equal((await api(guest, "me")).groupTheme, "light");
  assert.deepEqual(await db.query("SELECT theme FROM appearance_templates"), [{ theme: "oled" }]);
  assert.notEqual((await api(guest, "sync/snapshot")).epoch, epoch);
  assert.deepEqual(await db.query("SELECT 1 FROM sync_receipts"), []);
  const [restored] = await db.query<{ handle: string; id: number }>(
    "SELECT handle,id FROM playlists",
  );
  assert.equal(restored?.handle, source?.handle);
  const records = (await api(guest, "sync/snapshot")).records;
  assert.equal(records.length, 5);
  assert.deepEqual((await api(owner, "settings-templates"))[0].settings, { hero: false });
  assert.deepEqual((await api(guest, "sync/snapshot")).defaults, { side: "Right", radius: 12 });
  assert.equal(records[0].value, "en");
  assert.equal(records[1].value, "Saved");
  assert.equal(records[2].name, "refresh:" + restored?.id);
  const [row] = await db.query<{ id: number; address: string }>("SELECT id,address FROM media");
  assert.equal(records[3].value.channel, row?.id);
  assert.equal(records[3].value.playlist, restored?.id);
  assert.deepEqual(records[4].value[1].scope, { playlist: restored?.id, group: "Sports" });
  assert.equal(vault(key).open(row?.address ?? ""), url);
  assert.equal((await api(owner, "me")).defaultTheme, "dark");
  await api(owner, "backups/schedule", { ...config, days: 1, keep: 7 }, 200, "PUT");
  const state = await api(owner, "backups");
  assert.ok(state.schedule.last > 0);
  assert.ok(state.files.some((f: string) => f.startsWith("auto-")));
  assert.ok(!JSON.stringify(state).includes(config.password));
  await api(guest, "backups/schedule", { enabled: false }, 403, "PUT");
  await api(owner, "backups/schedule", { ...config, days: 1, keep: 1 }, 200, "PUT");
  const rotated = await api(owner, "backups");
  assert.equal(rotated.files.filter((f: string) => f.startsWith("auto-")).length, 1);
  assert.ok(rotated.files.includes(name) && rotated.files.includes(result.recovery));
  const skipped = { cron: "0 2 8-14 MAR */7", zone: "America/New_York" };
  await api(
    owner,
    "backups/schedule",
    { ...config, days: 1, keep: 1, schedule: skipped },
    400,
    "PUT",
    latest,
  );
  const schedule = { rules: ["0 4 1,15 * *", "0 3 * * SUN"], zone: "Europe/Oslo" };
  await api(
    owner,
    "backups/schedule",
    { ...config, days: 1, keep: 1, schedule },
    200,
    "PUT",
    latest,
  );
  assert.equal((await api(owner, "backups")).schedule, null);
  await api(owner, "backups/schedule", { enabled: false }, 409, "PUT");
  assert.deepEqual(
    (await api(owner, "backups", undefined, 200, "GET", latest)).schedule.schedule,
    schedule,
  );
  await api(owner, "backups/schedule", { enabled: false }, 200, "PUT", latest);
  assert.equal((await api(owner, "backups")).schedule, null);
  await api(guest, "backups/" + name, undefined, 403, "DELETE");
  await api(owner, "backups/schedule.json", undefined, 404, "DELETE");
  await api(owner, "backups/" + name, undefined, 200, "DELETE");
  await api(owner, "backups/" + name, undefined, 404, "DELETE");
  await api(owner, "backups/" + name, undefined, 404);
  const family = await api(owner, "admin/profiles", { name: "PIN test", pin: "5681" });
  const login = (await api(guest, "me")).id;
  await api(
    owner,
    "admin/profiles/" + family.id + "/access",
    { revision: 1, account: login, watch: true, settings: true, sources: false },
    200,
    "PUT",
  );
  const protectedFile = await api(
    owner,
    "backups/" + (await api(owner, "backups", { ...config, username: "pin test" })).name,
  );
  await api(owner, "admin/profiles/" + family.id + "?revision=2", undefined, 200, "DELETE");
  const request = { ...protectedFile, password: config.password };
  const verified = await api(owner, "backups/preview", request);
  assert.equal(verified.accounts[0].protected, true);
  assert.equal(verified.accounts[0].exists, false);
  const approved = {
    ...request,
    review: verified.review,
    sections: config.sections,
    replace: false,
  };
  await api(owner, "backups/restore", { ...approved, family: [{ create: true }] }, 400);
  await api(owner, "backups/restore", {
    ...approved,
    family: [{ create: true, pin: "7541", map: [login] }],
  });
  const restoredProfile = (await api(guest, "profiles")).find(
    (p: { name: string }) => p.name === "PIN test",
  );
  assert.ok(restoredProfile.settings && !restoredProfile.sources);
  await api(guest, "profiles/" + restoredProfile.id + "/unlock", { pin: "5681" }, 403);
  await api(guest, "profiles/" + restoredProfile.id + "/unlock", { pin: "7541" });
});

test("encrypted profile transfer to a fresh server requires a new PIN and explicit login mapping", async (t) => {
  const { api: source, db: sourceDb } = await installation(t);
  const { api: target, db: targetDb } = await installation(t);
  const original = { username: "first-owner", password: token() };
  const replacement = { username: "second-owner", password: token() };
  await source("", "setup", original, 201);
  await target("", "setup", replacement, 201);
  const admin = await source("", "login", original);
  const owner = await target("", "login", replacement);
  const oldUser = { username: "former", password: token() };
  const newUser = { username: "recipient", password: token() };
  const other = { username: "former", password: token() };
  await source(admin, "users", { ...oldUser, newProfile: { name: "Shared", pin: "2345" } }, 201);
  const member = await source("", "login", oldUser);
  const [profile] = await source(member, "profiles");
  await source(member, "profiles/" + profile.id + "/unlock", { pin: "2345" });
  const playlist = "#EXTM3U\n#EXTINF:300,Transfer movie\nhttps://media.invalid/private.mp4";
  await source(member, "playlist", playlist);
  const [movie] = (await source(member, "library")).items;
  const [originalList] = await sourceDb.query<{ id: number }>(
    "SELECT id FROM playlists WHERE quick",
  );
  await source(member, "sync/push", {
    epoch: (await source(member, "sync/snapshot")).epoch,
    edits: [
      {
        id: crypto.randomUUID(),
        base: 0,
        name: "startChannel",
        value: { playlist: originalList?.id, channel: movie.id, identity: "b".repeat(64) },
      },
    ],
  });
  await source(member, "media/" + movie.id + "/progress", { revision: 0, seconds: 84 }, 200, "PUT");
  await source(member, "media/" + movie.id + "/favorite", { favorite: true }, 200, "PUT");
  const endpoint = { url: "https://addon.invalid/manifest.json", key: token() };
  await source(admin, "admin/connections", {
    label: "Private",
    kind: "addon",
    profiles: [profile.id],
    endpoint,
  });
  await source(
    admin,
    "admin/settings",
    { mode: "lock", profile: profile.id, name: "decoder", value: "SOFTWARE" },
    200,
    "PUT",
  );
  const password = token();
  const sections = ["settings", "providers", "activity", "lists"];
  const { name } = await source(admin, "backups", {
    username: "shared",
    password,
    sections,
    secrets: true,
  });
  const { file } = await source(admin, "backups/" + name);
  // A reused username and a colliding local media ID must not inherit anything.
  await target(owner, "users", other, 201);
  const recipient = await target(owner, "users", newUser, 201);
  await target(owner, "playlist", "#EXTINF:120,Existing\nhttps://media.invalid/existing.mp4");
  const preview = await target(owner, "backups/preview", { password, file });
  assert.equal(preview.accounts[0].protected, true);
  assert.equal(preview.accounts[0].grants[0].login, oldUser.username);
  const restore = { password, file, review: preview.review, sections, replace: false };
  const choice = { create: true, map: [recipient.id] };
  await target(owner, "backups/restore", { ...restore, family: [choice] }, 400);
  const result = await target(owner, "backups/restore", {
    ...restore,
    family: [{ ...choice, pin: "6789" }],
  });
  assert.ok(result.recovery);
  await target(member, "me", undefined, 401);
  assert.deepEqual(await target(await target("", "login", other), "profiles"), []);
  const login = await target("", "login", newUser);
  const [restored] = await target(login, "profiles");
  assert.notEqual(restored.id, profile.id);
  assert.equal(restored.name, "Shared");
  const unlock = "profiles/" + restored.id + "/unlock";
  await target(owner, unlock, { pin: "6789" }, 403);
  await target(login, unlock, { pin: "2345" }, 403);
  await target(login, unlock, { pin: "6789" });
  assert.equal((await target(login, "library")).items.length, 0);
  await target(login, "playlist", playlist);
  const [copy] = (await target(login, "library")).items;
  assert.notEqual(copy.id, movie.id);
  assert.equal(copy.title, movie.title);
  assert.equal(copy.favorite, true);
  assert.equal(copy.seconds, 84);
  const [newList] = await targetDb.query<{ id: number }>(
    "SELECT id FROM playlists WHERE quick ORDER BY id DESC LIMIT 1",
  );
  const startup = (await target(login, "sync/snapshot")).records.find(
    (row: { name: string }) => row.name === "startChannel",
  );
  assert.equal(startup.value.channel, copy.id);
  assert.equal(startup.value.playlist, newList?.id);
  assert.equal((await target(login, "sync/snapshot")).locks.decoder, "SOFTWARE");
  const [service] = (await target(login, "connections")).items;
  const reveal = "admin/connections/" + service.id + "/reveal";
  await target(login, reveal, { password: newUser.password }, 403);
  assert.deepEqual(await target(owner, reveal, { password: replacement.password }), endpoint);
  assert.equal((await target(owner, "library")).items[0].seconds, 0);
  const fresh = { username: "second", password: token() };
  await source(admin, "users", { ...fresh, newProfile: { name: "Recovery", pin: "0281" } }, 201);
  await sourceDb.query(
    "UPDATE accounts SET device_limit=6, playback_limit=2,can_import=false WHERE username='second'",
  );
  await source(admin, "admin/connections", {
    label: "Shared source",
    kind: "m3u",
    profiles: [profile.id, (await source(await source("", "login", fresh), "profiles"))[0].id],
    endpoint: { url: "https://example.invalid/list.m3u" },
  });
  const full = await source(admin, "backups", { password, sections, secrets: true });
  const archive = await source(admin, "backups/" + full.name);
  const reviewAll = await target(owner, "backups/preview", { password, file: archive.file });
  assert.equal(reviewAll.users.length, 2);
  const all = {
    password,
    file: archive.file,
    review: reviewAll.review,
    sections,
    replace: false,
    family: reviewAll.accounts.map(() => ({ create: true, pin: "7890" })),
  };
  await target(owner, "backups/restore", all, 400);
  const changed = { ...fresh, password: token() };
  await target(owner, "backups/restore", { ...all, users: [changed] });
  await target("", "login", fresh, 401);
  const created = await target("", "login", changed);
  await target(created, "backups", undefined, 403);
  const [access] = await target(created, "profiles");
  assert.equal(access.name, "Recovery");
  await target(created, "profiles/" + access.id + "/unlock", { pin: "7890" });
  assert.deepEqual(
    await targetDb.query(
      "SELECT admin,can_import,device_limit,playback_limit FROM accounts WHERE username='second'",
    ),
    [{ admin: false, can_import: false, device_limit: 6, playback_limit: 2 }],
  );
  assert.deepEqual(
    await targetDb.query(
      "SELECT count(*)::int AS n FROM catalog_jobs WHERE connection IS NOT NULL",
    ),
    [{ n: 1 }],
  );
  await target("", "login", other);
});

test("activity exports cross cursor boundaries and preserve Unicode without including addresses", async (t) => {
  const { api, db } = await installation(t);
  const admin = { username: "Owner", password: token() };
  await api("", "setup", admin, 201);
  const owner = await api("", "login", admin);
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,seconds)
    SELECT p.id,'film-'||n,'private','Café 🎬 '||n,'vod','Movies','',n
    FROM profiles p CROSS JOIN generate_series(1,1025) AS n`);
  const config = { password: token(), secrets: false, sections: ["activity"] };
  const { name } = await api(owner, "backups", config);
  const { file } = await api(owner, "backups/" + name);
  const archive = await decodeArchive(file, config.password);
  const media = archive.accounts[0]?.personal.map((x) => x.item);
  assert.ok(media);
  assert.equal(media.length, 1025);
  assert.equal(new Set(media.map((r) => r.fingerprint)).size, 1025);
  for (const row of media) {
    assert.equal(row.title, undefined);
    assert.equal(row.address, undefined);
  }
});

test("uploaded archives are private, authenticated and released on cancel or successful restore", async (t) => {
  const { api, db } = await installation(t);
  const admin = { username: "Owner", password: token() };
  await api("", "setup", admin, 201);
  const owner = await api("", "login", admin);
  const other = await api("", "login", admin);
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,seconds)
    SELECT p.id,'film-'||n,'private','Café 🎬 '||n,'vod','Movies','',n
    FROM profiles p CROSS JOIN generate_series(1,1025) AS n`);
  const password = token();
  const { name } = await api(owner, "backups", {
    password,
    sections: ["activity"],
    secrets: false,
  });
  const { file } = await api(owner, "backups/" + name);
  await api("", "backups/uploads", file, 401);
  await api(owner, "backups/uploads", "too short", 400);
  const preview = (source: object, status = 200, cookie = owner) =>
    api(cookie, "backups/preview", { password, ...source }, status);
  const saved = await preview({ name });
  assert.equal(saved.accounts[0].media, 1025);
  const original = await decodeArchive(file, password);
  const key = await archiveKey(password);
  const { accounts, ...metadata } = original;
  const old = encodeArchive(
    JSON.stringify({
      accounts: accounts.map(({ personal, ...a }) => ({
        ...a,
        tables: { media: personal.map(({ item: { type, ...r } }) => r) },
      })),
      ...metadata,
      version: 1,
    }),
    key,
  );
  assert.equal((await preview({ file: old })).accounts[0].media, 1025);
  const empty = Object.fromEntries(
    [
      "playlists",
      "media",
      "channel_groups",
      "playlist_items",
      "lineup",
      "lineup_selection",
      "group_order",
      "preferred_groups",
      "playlist_shows",
      "guide_settings",
      "hidden_channels",
      "channel_group_members",
      "channel_logos",
    ].map((name) => [name, []]),
  );
  const legacy = encodeArchive(
    JSON.stringify({
      ...metadata,
      version: 2,
      sections: ["activity", "library"],
      secrets: true,
      accounts: accounts.map(({ personal, ...a }) => ({
        ...a,
        tables: {
          ...empty,
          playlists: [{ id: 99, name: "Old playlist", handle: crypto.randomUUID() }],
          media: [
            {
              id: 99,
              title: "Old movie",
              address: "https://example.invalid/private.mp4",
              fingerprint: "film-1",
              seconds: 12,
              favorite: true,
            },
          ],
        },
      })),
    }),
    key,
  );
  const before = await preview({ file: legacy });
  assert.equal(before.legacy, true);
  assert.deepEqual(before.sections, ["activity", "providers"]);
  await api(owner, "backups/restore", {
    password,
    file: legacy,
    review: before.review,
    sections: before.sections,
    replace: true,
  });
  assert.deepEqual(await db.query("SELECT count(*)::int n FROM playlists"), [{ n: 0 }]);
  assert.deepEqual(await db.query("SELECT seconds FROM media WHERE fingerprint='film-1'"), [
    { seconds: 12 },
  ]);
  assert.deepEqual(await db.query("SELECT title FROM media WHERE title='Old movie'"), []);
  assert.equal((await preview({ file: legacy })).legacy, true);
  original.accounts[0]!.personal.at(-1)!.item.unexpected = "reject even the final batch";
  await preview({ file: encodeArchive(JSON.stringify(original), key) }, 400);
  await preview({ name, file }, 400);
  await preview({ name: "../" + name }, 404);
  const bad = await api(owner, "backups/uploads", file.slice(0, -12) + "AAAAAAAAAAAA");
  await preview(bad, 400);
  await api(owner, "backups/uploads/" + bad.uploadId, undefined, 204, "DELETE");
  await preview(bad, 404);
  // Expiry is also covered at the file lifetime boundary by the Rust unit suite.
  const ticket = await api(owner, "backups/uploads", file);
  await preview(ticket, 404, other);
  const view = await preview(ticket);
  assert.notEqual(view.review, saved.review);
  assert.equal(view.review, (await preview({ name })).review);
  await db.query("UPDATE media SET seconds=0");
  await api(owner, "backups/restore", {
    ...ticket,
    password,
    review: view.review,
    sections: ["activity"],
    replace: true,
  });
  await preview(ticket, 404);
  assert.deepEqual(await db.query("SELECT count(*)::int AS n FROM media WHERE seconds>0"), [
    { n: 1025 },
  ]);
});

test("only Replace clears newer activity omitted from a profile's sparse backup", async (t) => {
  const { api, db } = await installation(t);
  const login = { username: "Owner", password: token() };
  await api("", "setup", login, 201);
  const owner = await api("", "login", login);
  const profile = (await api(owner, "me")).profileId;
  await db.query(
    `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,favorite)
     SELECT $1,'item-'||n,'private','Item '||n,'live','Live','',n=1 FROM generate_series(1,3)n`,
    [profile],
  );
  const config = { password: token(), sections: ["activity"], secrets: false };
  const { name } = await api(owner, "backups", config);
  const source = { name, password: config.password };
  await api(owner, "users", { username: "Viewer", password: token(), newProfile: {} }, 201);
  await db.query(
    `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,favorite)
    SELECT id,'other','private','Other','live','Live','',true FROM profiles WHERE id<>$1`,
    [profile],
  );
  await db.query("UPDATE media SET favorite=false WHERE fingerprint='item-1'");
  await db.query(`UPDATE media SET favorite=true,seconds=23,completed=true,progress_updated=now(),
    live_watched=1,channel_name='Custom' WHERE fingerprint='item-2'`);
  for (const replace of [false, true]) {
    const { review } = await api(owner, "backups/preview", source);
    await api(owner, "backups/restore", { ...source, review, sections: config.sections, replace });
    assert.deepEqual(
      await db.query(`SELECT fingerprint FROM media WHERE favorite ORDER BY fingerprint`),
      (replace ? ["item-1", "other"] : ["item-1", "item-2", "other"]).map((fingerprint) => ({
        fingerprint,
      })),
    );
    assert.deepEqual(
      await db.query(`SELECT seconds,completed,progress_updated IS NOT NULL AS progress,
          live_watched,channel_name FROM media WHERE fingerprint='item-2'`),
      [
        {
          seconds: replace ? 0 : 23,
          completed: !replace,
          progress: !replace,
          live_watched: replace ? null : 1,
          channel_name: "Custom",
        },
      ],
    );
    assert.deepEqual(await db.query("SELECT revision FROM media WHERE fingerprint='item-3'"), [
      { revision: 0 },
    ]);
  }
});

test("Replace preserves unmatched activity when an old media ID now belongs to another title", async (t) => {
  const { api, db } = await installation(t);
  const login = { username: "Owner", password: token() };
  await api("", "setup", login, 201);
  const session = await api("", "login", login);
  const profile = (await api(session, "me")).profileId;
  await db.query(
    `INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,seconds)
       SELECT $1,'saved-'||n,'private','Movie '||n,'vod','','',n*60 FROM generate_series(1,2)n`,
    [profile],
  );
  const config = { password: token(), sections: ["activity"], secrets: false };
  const { name } = await api(session, "backups", config);
  const source = { name, password: config.password };
  await db.query("UPDATE media SET seconds=0");
  await db.query("UPDATE media SET fingerprint='unrelated' WHERE fingerprint='saved-2'");
  const { review } = await api(session, "backups/preview", source);
  await api(session, "backups/restore", {
    ...source,
    review,
    sections: config.sections,
    replace: true,
  });
  assert.deepEqual(await db.query("SELECT fingerprint,seconds FROM media ORDER BY id"), [
    { fingerprint: "saved-1", seconds: 60 },
    { fingerprint: "unrelated", seconds: 0 },
  ]);
  assert.deepEqual(
    await db.query(
      "SELECT data->>'fingerprint' AS pending FROM recovery_pending WHERE owner=$1 AND section='activity'",
      [profile],
    ),
    [{ pending: "saved-2" }],
  );
});

test("activity restore swaps existing Live TV history positions across batches", async (t) => {
  const { api, db } = await installation(t);
  const login = { username: "Owner", password: token() };
  await api("", "setup", login, 201);
  const owner = await api("", "login", login);
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider,live_watched)
    SELECT p.id,'channel-'||n,'private','Channel '||n,'live','Live','',n FROM profiles p CROSS JOIN generate_series(1,600)n`);
  const config = { password: token(), sections: ["activity"], secrets: false };
  const { name } = await api(owner, "backups", config);
  const input = { name, password: config.password };
  const { review } = await api(owner, "backups/preview", input);
  await db.query("UPDATE media SET live_watched=live_watched+1000");
  await db.query("UPDATE media SET live_watched=1601-live_watched");
  await api(owner, "backups/restore", {
    ...input,
    review,
    sections: config.sections,
    replace: false,
  });
  assert.deepEqual(
    await db.query("SELECT count(*)::int n FROM media WHERE fingerprint='channel-'||live_watched"),
    [{ n: 600 }],
  );
});

test("stream limits reject oversized uploads and exports without publishing partial files", async (t) => {
  const { api, db, home, base } = await installation(t, 1);
  const login = { username: "Owner", password: token() };
  await api("", "setup", login, 201);
  const owner = await api("", "login", login);
  assert.equal((await api(owner, "backups")).archiveLimit, 1048576);
  await api(owner, "backups/uploads", "A".repeat(1048577), 413);
  const interrupted = request(base + "/api/backups/uploads", {
    method: "POST",
    headers: {
      cookie: owner,
      "x-nuvora": "1",
      "content-type": "text/plain",
      "content-length": "8192",
    },
  });
  interrupted.on("error", () => {});
  interrupted.write("A".repeat(4096));
  const pending = async () =>
    (await readdir(join(home, "backups"))).some((f) => f.endsWith(".upload"));
  try {
    for (let i = 0; i < 100 && !(await pending()); i++) await pause(10);
    assert.ok(await pending());
  } finally {
    interrupted.destroy();
  }
  for (let i = 0; i < 100 && (await pending()); i++) await pause(10);
  assert.equal(await pending(), false);
  await db.query(`INSERT INTO media(owner,fingerprint,address,title,kind,category,provider)
    SELECT p.id,'film-'||n,'private',repeat('a',400),'vod','Movies','' FROM profiles p CROSS JOIN generate_series(1,2000)n`);
  const config = { password: token(), sections: ["activity"], secrets: false };
  const sparse = await api(owner, "backups", config);
  await api(owner, "backups/" + sparse.name, undefined, 200, "DELETE");
  await db.query("UPDATE media SET favorite=true,fingerprint=repeat('a',400)||id");
  await api(owner, "backups", config, 413);
  const settings = { ...config, sections: ["settings"] };
  const { name } = await api(owner, "backups", settings);
  const input = { name, password: settings.password };
  const { review } = await api(owner, "backups/preview", input);
  await api(
    owner,
    "backups/restore",
    { ...input, review, sections: settings.sections, replace: false },
    413,
  );
  assert.deepEqual(await readdir(join(home, "backups")), [name]);
  assert.deepEqual(await db.query("SELECT count(*)::int n FROM media"), [{ n: 2000 }]);
});
