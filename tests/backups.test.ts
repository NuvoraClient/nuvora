import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { connect } from "../packages/database/index.ts";
import { createApp } from "../server/app.ts";
import { decodeArchive } from "../server/archive.ts";
import { token, vault } from "../server/security.ts";

test("owner backups exclude secrets by default, restore encrypted sources and roll back failed imports", async (t) => {
  const db = await connect();
  const home = await mkdtemp(join(tmpdir(), "nv-archives-"));
  const key = token();
  const app = await createApp(db, { key, home });
  t.after(async () => {
    await app.close();
    await rm(home, { recursive: true, force: true });
  });
  async function api(
    cookie: string,
    path: string,
    body?: object | string,
    status = 200,
    method: "POST" | "PUT" | "GET" = body ? "POST" : "GET",
  ) {
    const res = await app.inject({
      method,
      url: "/api/" + path,
      headers: {
        cookie,
        "x-nuvora": "1",
        ...(typeof body === "string" ? { "content-type": "text/plain" } : {}),
      },
      payload: body,
    });
    assert.equal(res.statusCode, status, path + " " + res.body.slice(0, 100));
    return path === "login" ? "nuvora=" + res.cookies[0]?.value : res.body ? res.json() : null;
  }
  const admin = { username: "Owner", password: token() },
    member = { username: "Guest", password: token() };
  await api("", "setup", admin, 201);
  const owner = await api("", "login", admin);
  await api(owner, "users", member, 201);
  const guest = await api("", "login", member);
  const url = "https://example.invalid/private-token/movie.mp4";
  await api(guest, "playlist", "#EXTM3U\n#EXTINF:300,Movie\n" + url);
  const config = {
    password: token(),
    secrets: false,
    sections: ["settings", "activity", "library", "providers", "lists"],
  };
  await api(guest, "backups", undefined, 403);
  await api(guest, "backups", config, 403);
  await api(guest, "backups/restore", {}, 403);
  const { name } = await api(owner, "backups", config);
  const { file } = await api(owner, "backups/" + name);
  await api(guest, "backups/" + name, undefined, 403);
  const cleared = JSON.stringify(await decodeArchive(file, config.password));
  for (const forbidden of [url, member.password, config.password, "refresh_digest", "password"])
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
  const preview = await api(owner, "backups/preview", details);
  assert.equal(preview.accounts[1].media, 1);
  const restore = { ...details, sections: config.sections, replace: true, review: preview.review };
  await api(owner, "backups/restore", { ...restore, review: token() }, 409);
  await db.query("UPDATE accounts SET username='Other' WHERE username='guest'");
  await db.query("UPDATE server_settings SET default_theme='oled'");
  await api(owner, "backups/restore", restore, 409);
  assert.equal((await api(owner, "me")).defaultTheme, "oled");
  await db.query("UPDATE accounts SET username='guest' WHERE username='Other'");
  await db.query("DELETE FROM media");
  const result = await api(owner, "backups/restore", restore);
  assert.ok(result.recovery);
  const [row] = await db.query<{ address: string }>("SELECT address FROM media");
  assert.equal(vault(key).open(row?.address ?? ""), url);
  assert.equal((await api(owner, "me")).defaultTheme, "dark");
  await api(owner, "backups/schedule", { ...config, days: 1, keep: 7 }, 200, "PUT");
  const state = await api(owner, "backups");
  assert.ok(state.schedule.last > 0);
  assert.ok(state.files.some((f: string) => f.startsWith("auto-")));
  assert.ok(!JSON.stringify(state).includes(config.password));
});
