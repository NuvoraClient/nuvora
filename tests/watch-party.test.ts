import assert from "node:assert/strict";
import { once } from "node:events";
import test from "node:test";
import { WebSocket } from "ws";
import { token } from "./fixture-crypto.ts";
import { rustInstallation } from "./rust-installation.ts";

test("private parties isolate profiles, authorize each player and follow only host commands", async (t) => {
  const { api, base } = await rustInstallation(t);
  const owner = { username: "Owner", password: token() };
  await api("", "setup", owner, 201);
  const host = await api("", "login", owner);
  assert.equal((await api(host, "me")).watchPartyVersion, 1);
  const second = await api("", "login", owner);
  const creds = { username: "Viewer", password: token() };
  await api(host, "users", { ...creds, newProfile: {} }, 201);
  const guest = await api("", "login", creds);
  const path = "watch-parties",
    current = `${path}/current`;
  const work = { imdb: "tt1234567", title: "Synthetic series", season: 1, episode: 1 };
  const reserve = async (cookie: string) =>
    (await api(cookie, "folders/playback", {}, 201)).playbackId;
  const start = { work, playbackId: await reserve(host), duration: 90000, position: 0 };
  await api(guest, path, start, 410);
  await api(host, path, { ...start, work: { ...work, url: "private" } }, 400);
  const lobby = await api(host, path, start, 201);
  const { room, code } = lobby;
  assert.equal((await api(host, path, start, 201)).room, room);
  assert.match(code, /^\d{8}$/);
  await api("", `${path}/join`, { code }, 401);
  await api(host, current, undefined, 403, "GET", { "x-nuvora-profile": "0" });
  await api(host, `${path}/events?code=invalid`, undefined, 403);
  await api(host, `${path}/events`, undefined, 403, "GET", { origin: "https://wrong.invalid" });
  await api(second, `${path}/join`, { code }, 409);
  await api(guest, current, undefined, 404);
  const preview = await api(guest, `${path}/join`, { code, preview: true });
  assert.equal(preview.work.imdb, work.imdb);
  assert.equal(preview.members, undefined);
  const socket = new WebSocket(`${base.replace("http:", "ws:")}/api/watch-parties/events`, {
    headers: { cookie: host },
    origin: base,
  });
  t.after(() => socket.terminate());
  const hint = async () =>
    assert.equal(
      String((await once(socket, "message", { signal: AbortSignal.timeout(5000) }))[0]),
      "party",
    );
  await hint();
  const notified = hint();
  const member = await api(guest, `${path}/join`, { code });
  await notified;
  assert.equal((await api(guest, `${path}/join`, { code })).me, member.me);
  assert.equal(member.members.length, 2);
  assert.equal(member.code, null);
  assert.ok(!JSON.stringify(member).includes("playbackId"));
  const play = { room, revision: 0, action: "play" };
  await api(guest, `${current}/control`, play, 403);
  await api(guest, `${current}/manage`, { room }, 403);
  const report = {
    room,
    generation: 0,
    state: "ready",
    duration: 90000,
    playbackId: start.playbackId,
  };
  const status = (cookie: string, body: object, expected = 200) =>
    api(cookie, `${current}/status`, body, expected, "PUT");
  await status(guest, report, 410);
  const other = { ...report, playbackId: await reserve(guest) };
  await status(guest, { ...other, duration: 96000 }, 422);
  await status(guest, other);
  const playing = await api(host, `${current}/control`, play);
  assert.equal(playing.at - playing.now, 1500);
  await api(host, `${current}/control`, play, 409);
  assert.equal((await status(guest, { ...other, state: "buffering" })).playing, true);
  const stalled = await status(host, { ...report, state: "buffering", position: 3000 });
  assert.equal(stalled.playing, false);
  const recovered = await status(host, report);
  assert.equal(recovered.position, 3000);
  assert.equal(recovered.playing, true);
  const seek = await api(host, `${current}/control`, {
    room,
    revision: recovered.revision,
    action: "seek",
    position: 8000,
  });
  assert.equal((await api(guest, current)).position, 8000);
  const paused = await api(host, `${current}/control`, {
    room,
    revision: seek.revision,
    action: "pause",
    position: 8010,
  });
  assert.equal(paused.playing, false);
  await api(
    host,
    `${current}/control`,
    {
      room,
      revision: paused.revision,
      action: "next",
      work: { ...work, episode: 2 },
    },
    400,
  );
  const ended = await status(host, { room, generation: 0, state: "ended" });
  const next = await api(host, `${current}/control`, {
    room,
    revision: ended.revision,
    action: "next",
    work: { ...work, episode: 2 },
  });
  assert.equal(next.generation, 1);
  assert.equal(next.duration, 0);
  await status(guest, other, 409);
  await api(host, `playback/${start.playbackId}`, {}, 204, "DELETE");
  await status(host, { ...report, generation: 1 }, 410);
  await status(host, { ...report, generation: 1, playbackId: await reserve(host) });
  const rotated = await api(host, `${current}/manage`, { room, remove: member.me });
  assert.notEqual(rotated.code, code);
  await api(guest, current, undefined, 404);
  await api(guest, `${path}/join`, { code }, 404);
  await api(guest, `${path}/join`, { code: rotated.code });
  await api(guest, current, { room }, 204, "DELETE");
  await api(guest, `${path}/join`, { code: rotated.code });
  await api(host, current, { room }, 204, "DELETE");
  await api(guest, current, undefined, 404);
});

test("eight distinct viewers can share a movie and a revoked host closes the room", async (t) => {
  const { api } = await rustInstallation(t);
  const owner = { username: "Owner", password: token() };
  await api("", "setup", owner, 201);
  const host = await api("", "login", owner);
  const viewers: string[] = [];
  for (let i = 0; i < 8; i++) {
    const credentials = { username: `Viewer${i}`, password: token() };
    await api(host, "users", { ...credentials, newProfile: {} }, 201);
    viewers.push(await api("", "login", credentials));
  }
  const path = "watch-parties";
  const current = `${path}/current`;
  const { playbackId } = await api(host, "folders/playback", {}, 201);
  const { room, code } = await api(
    host,
    path,
    {
      work: { imdb: "tt7654321", title: "Movie" },
      playbackId,
      duration: 120000,
      position: 1500,
    },
    201,
  );
  await Promise.all(
    viewers.slice(0, 7).map(async (viewer) => {
      await api(viewer, `${path}/join`, { code, preview: true });
      await api(viewer, `${path}/join`, { code });
      const { playbackId } = await api(viewer, "folders/playback", {}, 201);
      await api(
        viewer,
        `${current}/status`,
        {
          room,
          playbackId,
          generation: 0,
          state: "ready",
          duration: 125000,
        },
        200,
        "PUT",
      );
    }),
  );
  const lobby = await api(host, current);
  assert.equal(lobby.members.length, 8);
  assert.ok(lobby.members.every((m: { state: string }) => m.state === "ready"));
  const ninth = viewers[7];
  const first = viewers[0];
  assert.ok(ninth && first);
  await api(ninth, `${path}/join`, { code }, 409);
  for (let i = 0; i < 9; i++) await api(ninth, `${path}/join`, { code: "invalid" }, 404);
  await api(ninth, `${path}/join`, { code }, 429);
  await api(host, `playback/${playbackId}`, {}, 204, "DELETE");
  await api(host, `${current}/control`, { room, revision: 0, action: "play" }, 410);
  await api(host, "logout", {}, 204);
  await api(host, current, undefined, 401);
  await new Promise((resolve) => setTimeout(resolve, 3000));
  await api(first, current, undefined, 404);
});
