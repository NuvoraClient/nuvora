import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { token } from "./fixture-crypto.ts";
import { rustInstallation } from "./rust-installation.ts";

test("advanced refresh schedules survive legacy reads, conflicting writes and competing devices", async (t) => {
  const { api, db } = await rustInstallation(t);
  const credentials = { username: "Owner", password: token() };
  await api("", "setup", credentials, 201);
  const first = await api("", "login", credentials);
  const second = await api("", "login", credentials);
  const headers = { "x-nuvora-schedules": "2" };
  const schedule = {
    zone: "Europe/Oslo",
    slots: [
      { minute: 420, days: [1, 2, 3, 4, 5] },
      { minute: 450, days: [1, 3] },
      { minute: 585, days: [6, 0] },
    ],
  };
  const invalid = {
    ...schedule,
    slots: [
      { minute: 60, days: [2] },
      { minute: 70, days: [2] },
    ],
  };
  const source = {
    label: "Family",
    kind: "premiumize",
    endpoint: { url: "https://www.premiumize.me", key: token() },
    hours: 1,
    allProfiles: true,
    schedule,
  };
  await api(first, "admin/connections", { ...source, schedule: invalid }, 400, "POST", headers);
  const created = await api(first, "admin/connections", source, 200, "POST", headers);
  const [legacy] = await api(second, "admin/connections");
  assert.equal(legacy.hours, 0);
  assert.equal(legacy.schedule, null);
  const path = "admin/connections/" + created.id;
  await api(second, path, { ...source, schedule: null, revision: legacy.revision }, 409, "PUT");
  assert.deepEqual(
    (await api(first, "connections", undefined, 200, "GET", headers)).items[0].schedule,
    schedule,
  );
  const interval = { intervalMinutes: 20 };
  await api(
    first,
    path,
    { ...source, schedule: interval, revision: legacy.revision },
    200,
    "PUT",
    headers,
  );
  assert.deepEqual(
    (await api(first, "admin/connections", undefined, 200, "GET", headers))[0].schedule,
    interval,
  );

  const personal = await api(
    first,
    "connections",
    { ...source, allProfiles: false },
    200,
    "POST",
    headers,
  );
  const update = {
    revision: personal.revision,
    scheduleOnly: true,
    hours: 1,
    schedule: interval,
    guideHours: 0,
  };
  const mine = "connections/" + personal.id;
  await api(first, "connections/" + created.id, update, 404, "PUT", headers);
  await api(first, mine, { ...update, schedule: invalid }, 400, "PUT", headers);
  await api(first, mine, { ...update, guideHours: 2 }, 400, "PUT", headers);
  await api(first, mine, update, 200, "PUT", headers);
  await api(first, mine, update, 409, "PUT", headers);
  const saved = (await api(second, "connections", undefined, 200, "GET", headers)).items.find(
    (r: { id: number }) => r.id === personal.id,
  );
  assert.deepEqual(saved.schedule, interval);
  assert.ok(saved.libraryDue > Date.now() / 1000);
  assert.equal(saved.guideDue, null);
  await api(first, "playlist", "#EXTM3U\n#EXTINF:-1,Channel\nhttps://example.invalid/live");
  const [list] = await db.query<{ id: number }>(
    "SELECT id FROM playlists WHERE connection IS NULL",
  );
  const playlist = list?.id;
  const name = "refresh:" + playlist;
  const epoch = (await api(first, "sync/snapshot")).epoch;
  const push = (value: object, modern = true, status = 200) =>
    api(
      first,
      "sync/push",
      { epoch, edits: [{ id: randomUUID(), name, value, base: 0 }] },
      status,
      "POST",
      modern ? headers : {},
    );
  const plan = { playlist: 1, guide: 1, schedule, guideSchedule: interval };
  await push({ ...plan, schedule: invalid }, true, 400);
  assert.equal((await push(plan)).results[0].status, "ok");
  assert.equal((await push({ playlist: 1, guide: 1 }, false)).results[0].status, "locked");
  const read = async (modern: boolean) =>
    (await api(second, "sync/snapshot", undefined, 200, "GET", modern ? headers : {})).records.find(
      (r: { name: string }) => r.name === name,
    ).value;
  assert.deepEqual(await read(true), plan);
  assert.deepEqual(await read(false), { playlist: 0, guide: 0 });
  const lease = { playlist, kind: "guide", hours: 1, action: "claim" };
  assert.equal((await api(first, "sync/lease", lease)).granted, false);
  const claim = (cookie: string, values: object) =>
    api(cookie, "sync/lease", { ...lease, ...values }, 200, "POST", headers);
  assert.equal((await claim(first, interval)).granted, true);
  assert.equal((await claim(second, interval)).granted, false);
  await claim(first, { ...interval, action: "done" });
  assert.equal((await claim(second, interval)).granted, false);
  await db.query(
    "UPDATE refresh_leases SET updated=now()-interval '21 minutes' WHERE playlist=$1",
    [playlist],
  );
  assert.equal((await claim(second, interval)).granted, true);
  const current = { kind: "playlist", scheduled: Math.floor(Date.now() / 1000) - 60 };
  assert.equal((await claim(first, current)).granted, true);
  await claim(first, { ...current, action: "done" });
  assert.equal((await claim(second, current)).granted, false);
  await db.query(
    "UPDATE refresh_leases SET updated=now()-interval '16 minutes' WHERE playlist=$1",
    [playlist],
  );
  assert.equal(
    (await claim(second, { ...current, scheduled: current.scheduled - 1800 })).granted,
    false,
  );
  assert.equal((await claim(second, current)).granted, true);

  const v3 = { "x-nuvora-schedules": "3" };
  const cron = { cron: "*/5 6-22 * * MON-SAT", zone: "Europe/Oslo" };
  await api(first, mine, { ...update, revision: saved.revision, schedule: cron }, 200, "PUT", v3);
  const connection = async (version: typeof headers) =>
    (await api(second, "connections", undefined, 200, "GET", version)).items.find(
      (r: { id: number }) => r.id === personal.id,
    );
  const masked = await connection(headers);
  assert.equal(masked.hours, 0);
  assert.equal(masked.schedule, null);
  await api(first, mine, { ...update, revision: masked.revision }, 409, "PUT", headers);
  assert.deepEqual((await connection(v3)).schedule, cron);

  const edits = [{ id: randomUUID(), name, value: { ...plan, schedule: cron }, base: 0 }];
  const result = await api(first, "sync/push", { epoch, edits }, 200, "POST", v3);
  assert.equal(result.results[0].status, "ok");
  assert.deepEqual(await read(true), { playlist: 0, guide: 1, guideSchedule: interval });
  assert.equal((await push(plan)).results[0].status, "locked");
  await db.query("DELETE FROM refresh_leases WHERE playlist=$1", [playlist]);
  assert.equal((await claim(first, current)).granted, false);
  assert.equal(
    (await api(first, "sync/lease", { ...lease, ...current }, 200, "POST", v3)).granted,
    true,
  );
  const latest = { "x-nuvora-schedules": "4" };
  const multi = { zone: cron.zone, rules: [cron.cron, "30 9 * * SUN"] };
  const change = { ...update, revision: (await connection(v3)).revision };
  for (const rules of [[cron.cron], [cron.cron, cron.cron], [cron.cron, "0 0 31 FEB *"]]) {
    await api(first, mine, { ...change, schedule: { zone: cron.zone, rules } }, 400, "PUT", latest);
  }
  await api(first, mine, { ...change, schedule: multi }, 200, "PUT", latest);
  const older = await connection(v3);
  assert.equal(older.hours, 0);
  assert.equal(older.schedule, null);
  await api(first, mine, { ...update, revision: older.revision }, 409, "PUT", v3);
  assert.deepEqual((await connection(latest)).schedule, multi);
  const rulesEdit = { id: randomUUID(), name, value: { ...plan, schedule: multi }, base: 0 };
  assert.equal(
    (await api(first, "sync/push", { epoch, edits: [rulesEdit] }, 200, "POST", latest)).results[0]
      .status,
    "ok",
  );
  assert.equal(
    (
      await api(
        first,
        "sync/push",
        { epoch, edits: [{ ...rulesEdit, id: randomUUID(), value: plan }] },
        200,
        "POST",
        v3,
      )
    ).results[0].status,
    "locked",
  );
});
