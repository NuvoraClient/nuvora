import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { cp, mkdtemp, rm, stat, truncate } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import jsQR from "jsqr";
import { chromium, type Locator, type Page } from "playwright";
import { build } from "vite";
import { connect } from "../packages/database/index.ts";
import { token } from "./fixture-crypto.ts";
import { disposable, rustProcess } from "./rust-process.ts";

async function field(rule: Locator, index: number) {
  const button = rule.locator(".cron-fields button").nth(index);
  if ((await button.getAttribute("aria-expanded")) !== "true") await button.click();
  return rule.locator(".cron-panel");
}
async function pickValue(rule: Locator, index: number, value: number) {
  const panel = await field(rule, index);
  await panel.getByRole("button", { name: "One value" }).click();
  await panel.getByRole("combobox").selectOption(String(value));
  await panel.getByRole("button", { name: "Done" }).click();
}
async function pickDays(rule: Locator, days: "Weekdays" | "Weekends") {
  const panel = await field(rule, 4);
  await panel.getByRole("button", { name: days }).click();
  await panel.getByRole("button", { name: "Done" }).click();
}

const root = await mkdtemp(join(tmpdir(), "nuvora-web-"));
const web = join(root, "dist/web");
const db = await connect(undefined, disposable());
let candidate: Awaited<ReturnType<typeof rustProcess>> | undefined;
const setupCode = token();
const browser = await chromium.launch({
  channel: process.env.NUVORA_BROWSER || "chrome",
  headless: true,
});
const errors: string[] = [];
const password = token();
async function capture(page: Page, name: string) {
  assert.ok(
    await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth),
    name,
  );
  assert.ok(
    await page
      .locator("header nav button")
      .evaluateAll((buttons) => buttons.every((b) => b.scrollWidth <= b.clientWidth + 1)),
    "Header actions must fit",
  );
  if (process.env.NUVORA_SCREENSHOTS)
    await page.screenshot({
      animations: "disabled",
      path: join(process.env.NUVORA_SCREENSHOTS, `${name}.png`),
    });
}
async function account(page: Page, username: string, action: string) {
  await page.getByLabel("Username").fill(username);
  await page.getByLabel("Password").fill(password);
  await page.getByRole("button", { name: action }).click();
}
try {
  await cp("dist/web", web, { recursive: true });
  await build({
    root: "tests/browser-player",
    base: "/player-test/",
    logLevel: "error",
    build: { outDir: join(web, "player-test"), emptyOutDir: false },
  });
  execFileSync("ffmpeg", [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=320x180:rate=12:duration=20",
    "-c:v",
    "libvpx",
    "-deadline",
    "realtime",
    join(web, "clip.webm"),
  ]);
  execFileSync("ffmpeg", [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=256x144:duration=12",
    "-c:v",
    "libx264",
    "-preset",
    "ultrafast",
    "-g",
    "50",
    "-f",
    "hls",
    "-hls_time",
    "2",
    "-hls_list_size",
    "0",
    join(web, "station.m3u8"),
  ]);
  const home = join(root, "private");
  candidate = await rustProcess(root, { NUVORA_SETUP_CODE: setupCode, NUVORA_HOME: home });
  const url = candidate.base;
  async function open(width = 1280) {
    const profile = await browser.newContext({ viewport: { width, height: 800 } });
    const page = await profile.newPage();
    page.setDefaultTimeout(7500);
    page.on("pageerror", (error) => errors.push(error.message));
    await page.goto(url);
    return page;
  }
  async function playbackFixture(session: Page) {
    const page = await session.context().newPage();
    page.setDefaultTimeout(7500);
    page.on("pageerror", (e) => errors.push(e.message));
    await page.goto(url + "/player-test/index.html");
    return page;
  }
  async function noLibrary(page: Page) {
    assert.equal(await page.getByRole("button", { name: "Library", exact: true }).count(), 0);
    assert.equal(await page.locator("video, .library, [aria-label='Search library']").count(), 0);
  }
  const admin = await open();
  // The provider integration suite tests Plex separately. Keep Chrome offline.
  await admin.route("**/plex/link", (r) => r.fulfill({ json: { code: "C7VF", ticket: token() } }));
  await admin.route("**/plex/servers", (r) =>
    r.fulfill({
      json: {
        pending: false,
        servers: [{ name: "Demo", host: "plex.invalid", local: false, selection: token() }],
      },
    }),
  );
  await admin.getByText("Set up Nuvora").waitFor();
  await admin.getByText(/NUVORA_SETUP_CODE/).waitFor();
  await admin.evaluate(() => document.fonts.ready);
  assert.ok(await admin.evaluate(() => document.fonts.check("800 32px Manrope")));
  await capture(admin, "setup");
  const setupField = admin.getByLabel("Setup code");
  await setupField.fill("incorrect");
  await account(admin, "owner", "Create administrator");
  await admin.getByText("Invalid setup code").waitFor();
  assert.equal(await admin.getByLabel("Username").inputValue(), "owner");
  assert.ok((await admin.getByLabel("Password").inputValue()) === password);
  await setupField.fill(setupCode);
  await admin.getByRole("button", { name: "Create administrator" }).click();
  const firstSource = admin.getByText("No connections yet.", { exact: true });
  await firstSource.waitFor();
  assert.equal(await admin.locator(".connection-guide li").count(), 3);
  // Dispatch in a single turn so none of the responses can arrive between events.
  const refreshes = await admin.evaluate(() => {
    const original = window.fetch;
    let count = 0;
    window.fetch = (input, init) => {
      if (input === "/api/me") count++;
      return original(input, init);
    };
    try {
      for (let i = 0; i < 10; i++) window.dispatchEvent(new Event("focus"));
      return count;
    } finally {
      window.fetch = original;
    }
  });
  assert.equal(refreshes, 1, "overlapping focus events should share one account read");
  await noLibrary(admin);
  assert.equal(await admin.getByText("Watch on Android").count(), 0);
  await admin.mouse.move(0, 0);
  await capture(admin, "first-source");
  await admin.setViewportSize({ width: 375, height: 800 });
  await capture(admin, "first-source-mobile");
  await admin.setViewportSize({ width: 1280, height: 800 });
  const log = admin.getByRole("region", { name: "Audit log" });
  const usersPage = admin.getByRole("button", { name: "Users", exact: true });
  const tools = admin.getByRole("button", { name: "More tools" });
  const profilesPage = admin.getByRole("button", { name: "Profiles", exact: true });
  await admin.getByText("The web version is still in development.").waitFor();
  assert.equal(await admin.getByRole("button", { name: /^Groups$|^Theme templates$/ }).count(), 0);
  const auditButton = admin.getByRole("button", { name: "Audit log" });
  await auditButton.click();
  await log.getByText("No administrative changes yet.").waitFor();
  assert.equal(await admin.evaluate(() => document.activeElement?.id), "dashboard-page");
  await usersPage.click();
  await admin.getByRole("button", { name: "Synchronization", exact: true }).click();
  const sync = admin.getByRole("dialog", { name: "Synchronization" });
  await sync.getByText("Waiting for first sync").first().waitFor();
  await sync
    .getByText(/^Web .*Current/)
    .first()
    .waitFor();
  assert.equal(await sync.getByRole("combobox").count(), 0);
  await sync.getByLabel("Close synchronization").click();
  await admin.getByRole("button", { name: "Settings templates", exact: true }).click();
  const custom = admin.getByRole("dialog", { name: "Settings templates" });
  await custom.getByLabel("Name", { exact: true }).fill("Night mode");
  await admin.route("**/api/me", async (route) => {
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), serverVersion: "0.3.0" } });
  });
  const reloadNotice = admin.getByText(/The web interface has changed/);
  await admin.evaluate(() => window.dispatchEvent(new Event("focus")));
  await reloadNotice.waitFor({ state: "attached" });
  assert.equal(await custom.getByLabel("Name", { exact: true }).inputValue(), "Night mode");
  await admin.unroute("**/api/me");
  await admin.evaluate(() => window.dispatchEvent(new Event("focus")));
  await reloadNotice.waitFor({ state: "detached" });
  await custom.locator("summary").filter({ hasText: "Appearance" }).click();
  await custom.getByLabel("Accent", { exact: true }).fill("#16AEDE");
  await custom.locator("summary").filter({ hasText: "Playback segments" }).click();
  await custom
    .getByLabel("Skip intro", { exact: true })
    .selectOption({ label: "Skip automatically" });
  await custom.locator("summary").filter({ hasText: "Sources" }).click();
  await custom.getByRole("button", { name: "Include Metadata provider" }).click();
  await custom.getByLabel("Title details from").selectOption("cinemeta");
  await custom.locator("summary").filter({ hasText: "General" }).click();
  await custom.getByRole("button", { name: "Include Home row order" }).click();
  await custom.getByRole("button", { name: "Later", exact: true }).click();
  assert.equal(await custom.locator(".setting-preview button").first().innerText(), "movies");
  await custom.locator("summary").filter({ hasText: "Navigation" }).click();
  await custom.getByRole("button", { name: "Include Navigation", exact: true }).click();
  await custom.getByRole("button", { name: "Add tab", exact: true }).click();
  await custom
    .locator("details")
    .filter({ hasText: "Add tab" })
    .getByRole("button", { name: "Exclude" })
    .click();
  await custom.getByRole("button", { name: "Save", exact: true }).click();
  await custom.getByText("Saved. Previous recipients are unchanged.").waitFor();
  await custom.getByLabel("Change", { exact: true }).selectOption("default");
  admin.once("dialog", (dialog) => dialog.accept());
  await custom.getByRole("button", { name: "Confirm change" }).click();
  await custom.getByText("Settings updated.").waitFor();
  await custom.getByRole("button", { name: "Close", exact: true }).click();
  await admin.getByRole("button", { name: "Settings templates", exact: true }).click();
  const deleteTemplate = custom.getByRole("button", { name: "Delete Night mode" });
  admin.once("dialog", (d) => d.dismiss());
  await deleteTemplate.click();
  admin.once("dialog", (d) => d.accept());
  await deleteTemplate.click();
  await custom.getByText("Deleted Night mode.").waitFor();
  await admin.keyboard.press("Escape");
  await admin.getByRole("button", { name: "Settings templates", exact: true }).click();
  await custom.getByText("No saved templates yet.").waitFor();
  await admin.keyboard.press("Escape");
  // Automatic follows the browser region. Exercise both explicit clocks
  // without depending on the runner's time zone or hour cycle.
  const appearance = admin
    .locator("aside[aria-label=Dashboard]")
    .getByRole("button", { name: "Appearance", exact: true });
  const dashboardClock = admin.getByRole("combobox", { name: "Time format", exact: true });
  await appearance.click();
  assert.equal(await dashboardClock.inputValue(), "Automatic");
  await dashboardClock.selectOption("24-hour");
  await admin.keyboard.press("Escape");
  await admin.getByRole("button", { name: "Backups", exact: true }).click();
  const backups = admin.getByRole("region", { name: "Backups" });
  await backups.getByText("No backups yet").waitFor();
  await backups.getByRole("button", { name: "Create backup" }).click();
  const archivePass = token();
  const passphrase = admin.getByLabel("Archive passphrase");
  await passphrase.fill(archivePass);
  const download = admin.waitForEvent("download");
  await admin.getByRole("button", { name: "Create and download" }).click();
  assert.match((await download).suggestedFilename(), /^manual-.*\.nuvora$/);
  assert.match((await download).url(), /\/api\/backups\/manual-.*\.nuvora\?download=1$/);
  await backups.getByText("Encrypted backup created.").waitFor();
  // Extend the disposable archive past the inline ceiling. Its authenticated
  // contents are restored to the original length before previewing it.
  const path = join(home, "backups", (await download).suggestedFilename());
  const originalBytes = (await stat(path)).size;
  const size = 129 * 1024 * 1024;
  await truncate(path, size);
  const session = await admin.context().newCDPSession(admin);
  const heap = async () => {
    const usage = await session.send("Runtime.getHeapUsage");
    return usage.usedSize + usage.backingStorageSize;
  };
  const beforeDownload = await heap();
  const large = admin.waitForEvent("download");
  await backups.getByRole("button", { name: "Download", exact: true }).click();
  assert.equal((await stat(await (await large).path())).size, size);
  const growth = (await heap()) - beforeDownload;
  console.log("Dashboard heap and backing store change in bytes", growth);
  assert.ok(growth < size / 4);
  await session.detach();
  await truncate(path, originalBytes);
  await backups.getByRole("button", { name: "Restore", exact: true }).click();
  await passphrase.fill(archivePass);
  await admin.getByRole("button", { name: "Preview import" }).click();
  await admin.getByText(/Existing profile/).waitFor();
  await admin.keyboard.press("Escape");
  await backups.getByRole("button", { name: "Restore from file" }).click();
  await admin.getByLabel("Select backup").setInputFiles(await (await download).path());
  await passphrase.fill(archivePass);
  const uploaded = admin.waitForResponse(
    (r) => r.url().endsWith("/backups/uploads") && r.status() === 200,
  );
  await admin.getByRole("button", { name: "Preview import" }).click();
  await uploaded;
  await admin.getByText(/Existing profile/).waitFor();
  const discarded = admin.waitForResponse(
    (r) => r.url().includes("/backups/uploads/") && r.status() === 204,
  );
  await admin.keyboard.press("Escape");
  await discarded;
  await backups.getByRole("button", { name: "Set schedule" }).click();
  await passphrase.fill(archivePass);
  await admin.getByLabel("Keep copies").fill("3");
  const backupRule = admin.locator(".cron-rule").first();
  await pickValue(backupRule, 1, 4);
  await pickValue(backupRule, 0, 45);
  await pickDays(backupRule, "Weekdays");
  await admin.getByRole("button", { name: "Save schedule" }).click();
  await backups.getByText(/At 04:45 on weekdays .*Keep 3/).waitFor();
  await capture(admin, "backups");
  await backups.getByRole("button", { name: "Edit schedule" }).click();
  assert.equal(await admin.getByLabel("Keep copies").inputValue(), "3");
  assert.equal(await backupRule.locator("code").innerText(), "45 4 * * 1,2,3,4,5");
  await field(backupRule, 4);
  assert.equal(
    await backupRule.getByRole("button", { name: "Sun", exact: true }).getAttribute("aria-pressed"),
    "false",
  );
  admin.once("dialog", (d) => d.accept());
  await admin.getByRole("button", { name: "Turn off" }).click();
  await backups.getByRole("button", { name: "Set schedule" }).waitFor();
  await usersPage.click();
  assert.equal(await admin.getByRole("button", { name: "Addon policy" }).count(), 0);
  await admin.getByRole("button", { name: "Add user" }).click();
  await admin.getByLabel("Create a new profile").check();
  await account(admin, "viewer", "Create user");
  const family = admin.getByRole("dialog", { name: "Profiles", exact: true });
  const viewerRow = admin.getByRole("button", { name: "Manage viewer", exact: true });
  await admin.getByRole("button", { name: "Devices for viewer" }).waitFor();
  assert.equal(
    await admin.locator(".user-editor input:visible,.user-editor select:visible").count(),
    0,
  );
  const viewerGrant = family.locator("form.grant").filter({ hasText: "viewer" });
  const openViewer = async () => {
    await profilesPage.click();
    await viewerRow.click();
    await family.getByRole("button", { name: "Access", exact: true }).click();
  };
  for (let cycle = 0; cycle < 2; cycle++) {
    await openViewer();
    assert.equal(await viewerGrant.getByLabel(/Record & timeshift/).count(), 0);
    const settings = viewerGrant.getByLabel(/Change settings/);
    const wasChecked = await settings.isChecked();
    await settings.click();
    assert.equal(await settings.isChecked(), !wasChecked);
    await viewerGrant.getByRole("button", { name: "Apply", exact: true }).click();
    await family.getByText("Access updated").waitFor();
    await admin.keyboard.press("Escape");
    await usersPage.click();
  }
  await capture(admin, "accounts");
  const playerSettings = admin.getByRole("dialog", { name: "Devices for viewer" });
  await admin.getByRole("button", { name: "Devices for viewer" }).click();
  await playerSettings.getByLabel("Playback limit").fill("1");
  await playerSettings.getByRole("button", { name: "Save playback" }).click();
  await playerSettings.getByText("Playback limit saved (1).").waitFor();
  await playerSettings.getByLabel("Close", { exact: true }).click();
  const first = await open();
  await account(first, "viewer", "Sign in");
  await first.locator(".profile-identity").waitFor();
  const context = first.context();
  const original = (await context.cookies()).find((c) => c.name === "nuvora_refresh");
  assert.ok(original?.httpOnly);
  const another = await context.newPage();
  another.setDefaultTimeout(7500);
  let rotations = 0;
  context.on("request", (r) => {
    if (r.url() === `${url}/api/refresh`) rotations++;
  });
  await db.query(
    "UPDATE sessions SET access_expires=now() WHERE account=(SELECT id FROM accounts WHERE username='viewer')",
  );
  await Promise.all([first.reload(), another.goto(url)]);
  await Promise.all([first, another].map((page) => page.locator(".profile-identity").waitFor()));
  assert.equal(rotations, 1);
  assert.notEqual(
    (await context.cookies()).find((c) => c.name === "nuvora_refresh")?.value,
    original.value,
  );
  await another.close();
  await context.clearCookies({ name: "nuvora" });
  const playlist = `#EXTM3U\n#EXTINF:-1 group-title="Channels",Station One\n${url}/station.m3u8\n#EXTINF:20 group-title="Studio",Test pattern\n${url}/clip.webm`;
  assert.equal(await first.getByLabel("Playlist file").count(), 0);
  assert.equal(await first.getByText("Playlist import").count(), 0);
  // Seed the playback fixture through the authenticated API. The account UI has no uploader.
  await first.reload();
  await first.locator(".profile-identity").waitFor();
  const imported = await first.evaluate(async (data) => {
    const user = await (await fetch("/api/me")).json();
    const response = await fetch("/api/playlist", {
      method: "POST",
      headers: {
        "X-Nuvora": "1",
        "X-Nuvora-Profile": String(user.profileId),
        "X-Nuvora-Account": String(user.id),
        "Content-Type": "text/plain",
      },
      body: data,
    });
    return response.json();
  }, playlist);
  assert.equal(imported.processed, 2);
  await noLibrary(first);
  await capture(first, "profile");
  assert.equal(rotations, 2);
  const primary = await playbackFixture(first);
  await primary.getByText("live", { exact: true }).click();
  await primary.waitForFunction(() => {
    const v = document.querySelector("video");
    return v && v.currentTime > 0.1 && v.videoWidth === 256;
  });
  await primary.getByText("vod", { exact: true }).click();
  await primary.waitForFunction(() => {
    const v = document.querySelector("video");
    return v && v.currentTime > 0.1 && v.videoWidth === 320;
  });
  await primary.getByText("Favorite", { exact: true }).click();
  await primary.getByText("Saved", { exact: true }).waitFor();
  const saved = primary.waitForResponse((r) => r.url().endsWith("/progress") && r.ok());
  await primary.locator("video").evaluate((v: HTMLVideoElement) => {
    v.currentTime = 8;
    v.pause();
  });
  await saved;
  await first.getByRole("button", { name: "Devices" }).click();
  const rename = first.getByRole("button", { name: /Rename device #/ });
  await rename.click();
  const deviceName = first.getByLabel("Device name", { exact: true });
  await deviceName.fill("Bedroom");
  await first.getByRole("button", { name: "Cancel", exact: true }).click();
  await rename.click();
  assert.equal(await deviceName.inputValue(), "");
  await deviceName.fill("Living room TV");
  await first.getByRole("button", { name: "Save name" }).click();
  await first.getByText(/Device #\d+ renamed/).waitFor();
  await first.getByRole("button", { name: "Refresh", exact: true }).click();
  await first.getByText("Living room TV", { exact: true }).waitFor();
  await capture(first, "named-device");
  await first.getByText("Pair a device", { exact: true }).click();
  const code = await first.locator("output").innerText();
  await first.getByLabel("Close", { exact: true }).click();
  const second = await open(375);
  await second.getByText("Sign in with a pairing code", { exact: true }).click();
  await second.getByLabel("Pairing code", { exact: true }).fill(code);
  let manualAttempts = 0;
  second.on("request", (r) => {
    if (r.url().endsWith("/pairing/redeem")) manualAttempts++;
  });
  const checkCode = second.getByRole("button", { name: "Check code" });
  await checkCode.click();
  await second.getByText("viewer", { exact: true }).waitFor();
  assert.equal(manualAttempts, 0);
  assert.equal((await second.context().cookies()).length, 0);
  assert.ok(!(await second.locator("body").innerText()).includes(code));
  await second.getByRole("button", { name: "Back to sign-in" }).click();
  await second.getByText("Sign in with a pairing code", { exact: true }).click();
  const manualInput = second.getByLabel("Pairing code", { exact: true });
  assert.equal(await manualInput.inputValue(), "");
  await manualInput.fill(code.toLowerCase());
  await checkCode.click();
  await second.getByText("viewer", { exact: true }).waitFor();
  await capture(second, "manual-confirmation");
  await second.getByRole("button", { name: "Confirm sign-in" }).click();
  await second.locator(".profile-identity").waitFor();
  await noLibrary(second);
  assert.equal(manualAttempts, 1);
  await second.getByRole("button", { name: "Devices", exact: true }).click();
  const mobileDevices = second.getByRole("dialog", { name: "Nuvora Connect" });
  await mobileDevices
    .getByText(/^Signed in /)
    .first()
    .waitFor();
  await mobileDevices.getByText("No active players").first().waitFor();
  const localDevice = mobileDevices.locator(".user").filter({ hasText: "This device" });
  await localDevice.getByRole("button", { name: /Rename device/ }).click();
  const nameInput = localDevice.getByLabel("Device name");
  await nameInput.fill("!Invalid");
  assert.ok(await nameInput.evaluate((el: HTMLInputElement) => !el.validity.valid));
  await nameInput.fill("Phone");
  await capture(second, "rename-mobile");
  assert.ok(await mobileDevices.evaluate((el) => el.scrollWidth <= el.clientWidth));
  const saveName = localDevice.getByRole("button", { name: "Save name" });
  await saveName.click();
  await localDevice.getByText("Phone", { exact: true }).waitFor();
  await localDevice.getByRole("button", { name: /Rename device/ }).click();
  await nameInput.fill("");
  await saveName.click();
  await mobileDevices.getByText(/Name removed/).waitFor();
  await mobileDevices.getByLabel("Close", { exact: true }).click();
  const resumed = await playbackFixture(second);
  await resumed.getByText("continue", { exact: true }).click();
  await resumed.waitForFunction(() => {
    const v = document.querySelector("video");
    return v && v.currentTime >= 8 && v.readyState >= 2;
  });

  await primary.locator("video").evaluate((v: HTMLVideoElement) => {
    void v.play().catch(() => {});
  });
  await primary.getByText(/Playback limit reached/).waitFor();
  assert.ok(
    await primary
      .locator("video")
      .evaluate((v: HTMLVideoElement) => v.paused && !v.hasAttribute("src") && v.readyState === 0),
  );
  const freed = resumed.waitForResponse(
    (r) => r.url().includes("/api/playback/") && r.request().method() === "DELETE" && r.ok(),
  );
  await resumed.locator("video").evaluate((v: HTMLVideoElement) => v.pause());
  await freed;
  await primary.getByRole("button", { name: "Reopen" }).click();
  await primary.waitForFunction(() => {
    const v = document.querySelector("video");
    return v && !v.paused && v.readyState >= 2;
  });
  // Simulate a second client on this test session while keeping real session and reminder checks.
  const reported = await first.request.post(new URL("/api/devices/version", first.url()).href, {
    headers: { "X-Nuvora": "1", "X-Nuvora-Client": "android/5/4" },
    data: {
      platform: "android",
      version: "0.2.0-beta.4",
      build: 5,
      protocol: 4,
      checkedAt: Date.now(),
      result: "checked",
      latest: { version: "0.2.0-beta.5", build: 6 },
    },
  });
  assert.equal(reported.status(), 200);
  await admin.getByRole("button", { name: "Devices for viewer" }).click();
  await playerSettings.getByText("Update available · 0.2.0-beta.5").waitFor();
  if (process.env.NUVORA_SCREENSHOTS)
    await playerSettings
      .locator(".user")
      .filter({ hasText: "Living room TV" })
      .screenshot({
        animations: "disabled",
        path: join(process.env.NUVORA_SCREENSHOTS, "dashboard-update.png"),
      });
  await playerSettings.getByRole("button", { name: "Remind to update" }).click();
  await playerSettings.getByText(/Reminder queued/).waitFor();
  const stop = playerSettings.getByRole("button", { name: "Stop playback" });
  await playerSettings.getByText("1 active player").waitFor();
  await playerSettings.getByText("Living room TV", { exact: true }).waitFor();
  assert.doesNotMatch(await playerSettings.innerText(), /Test pattern|clip\.webm/);
  assert.equal(await playerSettings.getByRole("button", { name: /Rename device/ }).count(), 0);
  let stopTarget = "";
  admin.once("dialog", (d) => {
    stopTarget = d.message();
    return d.dismiss();
  });
  await stop.click();
  assert.match(stopTarget, /device #\d+ .*Living room TV/);
  const paused = primary.waitForResponse(
    (r) => r.url().includes("/api/playback/") && r.request().method() === "DELETE" && r.ok(),
  );
  await primary.locator("video").evaluate((v: HTMLVideoElement) => v.pause());
  await paused;
  const restarted = primary.waitForResponse(
    (r) => r.url().endsWith("/playback") && r.status() === 201,
  );
  await primary.locator("video").evaluate((v: HTMLVideoElement) => {
    v.currentTime = 0;
    void v.play().catch(() => {});
  });
  await restarted;
  await primary.waitForFunction(() => {
    const v = document.querySelector("video");
    return v && !v.paused && v.currentTime > 0;
  });
  admin.once("dialog", (d) => d.accept());
  await stop.click();
  await playerSettings.getByText(/Playback changed/).waitFor();
  await playerSettings.getByRole("button", { name: "Reload devices" }).click();
  await playerSettings.getByText("1 active player").waitFor();
  await capture(admin, "device-playback");
  admin.once("dialog", (d) => d.accept());
  await stop.click();
  await playerSettings.getByText(/Playback slots released/).waitFor();
  await playerSettings.getByRole("button", { name: "Refresh" }).click();
  await playerSettings.getByText("No active players").first().waitFor();
  assert.equal(await stop.count(), 0);
  await playerSettings.getByLabel("Close", { exact: true }).click();
  await primary.getByText(/Playback stopped or expired/).waitFor({ timeout: 15000 });
  assert.ok(
    await primary
      .locator("video")
      .evaluate((v: HTMLVideoElement) => v.paused && !v.hasAttribute("src") && v.readyState === 0),
  );
  await primary.close();
  await resumed.close();
  await second.getByRole("button", { name: "Appearance", exact: true }).click();
  await second.getByText("Light", { exact: true }).click();
  await second.locator('html[data-theme="light"]').waitFor();
  await second.getByLabel("Close appearance").click();
  await capture(second, "light");
  const defaultSaved = admin.waitForResponse(
    (r) => r.url().endsWith("/defaults/appearance") && r.ok(),
  );
  await appearance.click();
  await admin.getByLabel("Server default theme").selectOption("oled");
  await defaultSaved;
  await admin.keyboard.press("Escape");
  await admin.locator('html[data-theme="oled"]').waitFor();
  await second.reload();
  await second.locator('html[data-theme="light"]').waitFor();
  await second.getByRole("button", { name: "Appearance", exact: true }).click();
  await second.getByRole("button", { name: "Server default", exact: true }).click();
  await second.locator('html[data-theme="oled"]').waitFor();
  await capture(second, "inherited");
  await second.getByText("Light", { exact: true }).click();
  await second.locator('html[data-theme="light"]').waitFor();
  await second.getByLabel("Close appearance").click();
  await openViewer();
  await viewerGrant.getByLabel("Manage sources").uncheck();
  await viewerGrant.getByRole("button", { name: "Apply", exact: true }).click();
  await family.getByText("Access updated").waitFor();
  const openSettings = async () => {
    await family.getByRole("button", { name: "Settings", exact: true }).click();
    await family.getByLabel("Setting", { exact: true }).selectOption("theme");
    await family.getByLabel("Action", { exact: true }).selectOption("lock");
  };
  await openSettings();
  await family.getByLabel("Value", { exact: true }).selectOption({ label: "oled" });
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  for (const page of [first, second]) {
    await page.reload();
    await page.getByRole("button", { name: "viewer", exact: true }).click();
    await page.locator('html[data-theme="oled"]').waitFor();
  }
  await second.locator(".profile-identity").waitFor();
  assert.equal(await second.getByLabel("Playlist file").count(), 0);
  await capture(second, "restricted");
  await second.locator('html[data-theme="oled"]').waitFor();
  await second.getByRole("button", { name: "Appearance", exact: true }).click();
  await second.getByText(/Theme managed/).waitFor();
  assert.ok(await second.getByText("Dark", { exact: true }).isDisabled());
  await first.getByRole("button", { name: "Devices" }).click();
  first.once("dialog", (dialog) => dialog.accept());
  await first.getByText("Revoke", { exact: true }).click();
  await first.getByText("Revoke", { exact: true }).waitFor({ state: "detached" });
  await second.reload();
  await second.getByText("Welcome back", { exact: true }).waitFor();
  await family.getByLabel("Remove this lock").check();
  const unlocked = admin.waitForResponse((r) => r.url().endsWith("/admin/settings") && r.ok());
  await family.getByRole("button", { name: "Confirm removal" }).click();
  await unlocked;
  await family.getByText("Setting updated").waitFor();
  assert.equal(await family.getByLabel("Remove this lock").isChecked(), false);
  await admin.keyboard.press("Escape");
  await usersPage.click();
  await first.reload();
  await first.locator(".profile-identity").waitFor();
  await first.locator('html[data-theme="light"]').waitFor();
  await admin.getByRole("button", { name: "Reset password", exact: true }).click();
  const dialog = admin.getByRole("dialog", { name: "Reset user password" });
  await admin.setViewportSize({ width: 375, height: 720 });
  await capture(admin, "password-reset");
  assert.ok(await dialog.evaluate((el) => el.scrollWidth <= el.clientWidth));
  const nextPassword = token();
  await dialog.getByLabel("Your administrator password").fill(password);
  await dialog.getByLabel("New user password").fill(nextPassword);
  await dialog.getByLabel("Repeat new password").fill(token());
  const reset = dialog.getByRole("button", { name: "Reset and sign out devices" });
  await reset.click();
  await dialog.getByText("The new passwords do not match.").waitFor();
  await dialog.getByLabel("Repeat new password").fill(nextPassword);
  await reset.click();
  await admin.getByText(/Password reset for viewer/).waitFor();
  await first.reload();
  await first.getByText("Welcome back", { exact: true }).waitFor();
  await first.getByLabel("Username").fill("viewer");
  await first.getByLabel("Password", { exact: true }).fill(nextPassword);
  await first.getByRole("button", { name: "Sign in", exact: true }).click();
  await first.locator(".profile-identity").waitFor();
  const memberDevices = admin.getByRole("button", { name: "Devices for viewer" });
  const sessions = admin.getByRole("dialog", { name: "Devices for viewer" });
  await admin.route(
    "**/api/users/*/devices",
    (route) =>
      route.fulfill({
        status: 503,
        json: { error: "Cannot list devices" },
      }),
    { times: 1 },
  );
  await memberDevices.click();
  await sessions.getByText("Reload devices").click();
  const revoke = sessions.getByRole("button", { name: "Revoke" });
  await revoke.waitFor();
  assert.equal(await sessions.getByText("Pair a device").count(), 0);
  assert.ok(await sessions.evaluate((el) => el.scrollWidth <= el.clientWidth));
  const limit = sessions.getByLabel("Device limit");
  await limit.fill("1");
  await sessions.getByText("Save limit", { exact: true }).click();
  await sessions.getByText("Device limit saved (1).").waitFor();
  await capture(admin, "member-devices");
  await sessions.getByLabel("Playback limit").fill("");
  await sessions.getByRole("button", { name: "Save playback" }).click();
  await sessions.getByText("Playback limit removed.").waitFor();
  await first.reload();
  await first.getByRole("button", { name: "Devices", exact: true }).click();
  await first.getByText(/administrator set a device limit of 1/).waitFor();
  await first.getByLabel("Close", { exact: true }).click();
  await second.getByLabel("Username").fill("viewer");
  await second.getByLabel("Password", { exact: true }).fill(nextPassword);
  await second.getByRole("button", { name: "Sign in", exact: true }).click();
  await second.getByText(/Device limit reached/).waitFor();
  await limit.fill("");
  await sessions.getByText("Save limit", { exact: true }).click();
  await sessions.getByText("Device limit removed.").waitFor();
  admin.once("dialog", (d) => d.dismiss());
  await revoke.click();
  admin.once("dialog", (d) => d.accept());
  await revoke.click();
  await sessions.getByText("No active devices.").waitFor();
  await sessions.getByLabel("Close", { exact: true }).click();
  await admin.route(
    "**/api/audit",
    (route) =>
      route.fulfill({
        status: 503,
        json: { error: "Cannot list changes" },
      }),
    { times: 1 },
  );
  await admin.getByRole("button", { name: "More tools" }).click();
  await auditButton.click();
  await log.getByRole("button", { name: "Retry" }).click();
  await log.getByText(/Revoked device #/).waitFor();
  await log.getByText(/Stopped 1 player on device #/).waitFor();
  await log.getByText("Set device limit to 1").waitFor();
  await log.getByText("Reset password and signed out devices").waitFor();
  await log.getByText("owner → viewer").first().waitFor();
  await log.getByText("owner → Server").first().waitFor();
  await log.getByLabel("Filter events").selectOption("Settings");
  await log.getByText("Deleted settings template").waitFor();
  await log.getByLabel("Search loaded changes").fill("no matching change");
  await log.getByText("No matching changes in the loaded entries.").waitFor();
  await log.getByRole("button", { name: "Clear filters" }).click();
  assert.ok(await log.evaluate((el) => el.scrollWidth <= el.clientWidth));
  await capture(admin, "audit");
  await usersPage.click();
  await first.reload();
  await first.getByText("Welcome back", { exact: true }).waitFor();
  await first.getByLabel("Username").fill("viewer");
  await first.getByLabel("Password", { exact: true }).fill(nextPassword);
  await first.getByRole("button", { name: "Sign in", exact: true }).click();
  await first.locator(".profile-identity").waitFor();
  await first.getByRole("button", { name: "Devices", exact: true }).click();
  await first.getByText("Pair a device", { exact: true }).click();
  const withdrawn = await first.locator("output").innerText();
  await first.route(
    "**/api/pairing/cancel",
    (route) => route.fulfill({ status: 503, json: { error: "Cancellation unavailable" } }),
    { times: 1 },
  );
  await first.getByRole("button", { name: "Cancel code" }).click();
  await first.getByText("Cancellation unavailable").waitFor();
  assert.ok((await first.locator("output").innerText()) === withdrawn);
  await first.getByRole("button", { name: "Cancel code" }).click();
  await first.getByText("Code cancelled.").waitFor();
  assert.equal(await first.locator(".pair-code canvas").count(), 0);
  const denied = await fetch(url + "/api/pairing/preview", {
    method: "POST",
    headers: { "x-nuvora": "1", "content-type": "application/json" },
    body: JSON.stringify({ code: withdrawn }),
  });
  assert.equal(denied.status, 401);
  await first.getByText("Pair a device", { exact: true }).click();
  const canvas = first.locator(".pair-code canvas");
  await canvas.waitFor();
  const bounds = await canvas.boundingBox();
  assert.ok(bounds && bounds.width >= 180 && bounds.width === bounds.height);
  const pixels = await canvas.evaluate((el: HTMLCanvasElement) => {
    const { width, height } = el;
    const frame = el.getContext("2d")?.getImageData(0, 0, width, height);
    if (!frame) throw new Error("Missing QR image");
    return { width, height, data: Array.from(frame.data) };
  });
  const result = jsQR.default(new Uint8ClampedArray(pixels.data), pixels.width, pixels.height);
  assert.ok(result);
  const link = result.data;
  const manual = await first.locator("output").innerText();
  assert.ok(link === `${url}/#pair=${manual}`);
  await first.getByText(/Single use · Expires in/).waitFor();

  const activeTab = await admin.context().newPage();
  activeTab.setDefaultTimeout(7500);
  await activeTab.goto(link);
  await activeTab.getByRole("button", { name: "Users", exact: true }).waitFor();
  assert.equal(new URL(activeTab.url()).hash, "");
  await activeTab.close();

  const target = await browser.newPage({ viewport: { width: 375, height: 720 } });
  target.setDefaultTimeout(7500);
  target.on("pageerror", (e) => errors.push(e.message));
  let attempts = 0;
  let leaked = false;
  target.on("request", (r) => {
    if (r.url().endsWith("/pairing/redeem")) attempts++;
    if (r.url().includes(manual)) leaked = true;
  });
  await target.goto(link);
  await target.getByText("viewer", { exact: true }).waitFor();
  assert.equal(new URL(target.url()).hash, "");
  assert.equal(attempts, 0);
  assert.equal((await target.context().cookies()).length, 0);
  await capture(target, "confirm-qr");
  await target.getByRole("button", { name: "Back to sign-in" }).click();
  await target.getByText("Welcome back").waitFor();
  await target.goto(link);
  await target.getByRole("button", { name: "Confirm sign-in" }).click();
  await target.locator(".profile-identity").waitFor();
  assert.equal(attempts, 1);
  assert.equal(leaked, false);
  await first.getByText(/Code no longer active/).waitFor({ timeout: 10000 });
  assert.equal(await first.locator("output").count(), 0);
  await first.getByLabel("Close", { exact: true }).click();
  await target.getByRole("button", { name: "Sign out", exact: true }).click();
  await target.getByText("Welcome back").waitFor();
  await target.goto(link);
  await target.getByText("Invalid or expired pairing code").waitFor();
  assert.equal(attempts, 1);
  await target.close();

  await admin.getByRole("button", { name: "Add user" }).click();
  await admin.getByLabel("Username", { exact: true }).fill("guest");
  await admin.getByLabel("Password", { exact: true }).fill(password);
  await admin.getByRole("button", { name: "Create user" }).click();
  await admin.getByRole("button", { name: "Manage guest" }).waitFor();
  const guest = await open(375);
  await account(guest, "guest", "Sign in");
  await guest.getByText("Ask your administrator to assign you a profile.").waitFor();
  await tools.click();
  await admin.getByRole("button", { name: "Backups", exact: true }).click();
  await backups.getByText("Manual backup").waitFor();
  await capture(admin, "backups-mobile");
  const skip = admin.getByRole("link", { name: "Skip to Backups" });
  await skip.focus();
  await admin.keyboard.press("Enter");
  await admin.waitForFunction(() => document.activeElement?.id === "dashboard-page");
  await backups.getByRole("button", { name: "Restore from file" }).click();
  assert.ok(
    await admin
      .getByRole("dialog", { name: "Restore backup" })
      .evaluate((el) => el.scrollWidth <= el.clientWidth),
  );
  await admin.keyboard.press("Escape");
  const deleteCopy = backups.getByRole("button", { name: /Delete manual backup from/i });
  admin.once("dialog", (d) => d.dismiss());
  await deleteCopy.click();
  admin.once("dialog", (d) => d.accept());
  await deleteCopy.click();
  await backups.getByText("Backup deleted.").waitFor();
  assert.equal(await deleteCopy.count(), 0);
  await usersPage.click();
  await db.query(
    `INSERT INTO accounts(username,password,disabled,can_import)
     SELECT 'team_'||n,'unused',n=11,n<>12 FROM generate_series(10,21) n`,
  );
  const directory = admin.getByLabel("Search accounts");
  const filter = admin.getByLabel("Filter accounts");
  const sort = admin.getByLabel("Sort accounts");
  const names = admin.locator(".account-title strong");
  await db.query(
    `INSERT INTO accounts(username,password)
     SELECT 'bulk_'||n,'unused' FROM generate_series(1,10000) n`,
  );
  const slow = (url: URL) =>
    url.pathname === "/api/users/page" && url.searchParams.get("q") === "bulk_1";
  const release = Promise.withResolvers<void>();
  await admin.route(
    slow,
    async (route) => {
      const response = await route.fetch();
      await release.promise;
      await route.fulfill({ response });
    },
    { times: 1 },
  );
  const pendingSearch = admin.waitForRequest((req) => slow(new URL(req.url())));
  await directory.fill("bulk_1");
  await pendingSearch;
  const cancelled = admin.waitForEvent("requestfailed", (req) => slow(new URL(req.url())));
  await directory.fill("bulk_");
  await admin.getByText("Page 1 of 1000").waitFor();
  release.resolve();
  await cancelled;
  assert.equal(await names.count(), 10);
  await admin.getByText("Page 1 of 1000").waitFor();
  await db.query("DELETE FROM accounts WHERE username LIKE 'bulk%'");
  await admin.route(
    (url) => url.pathname === "/api/users/page" && url.searchParams.get("q") === "TEAM_",
    (route) =>
      route.fulfill({
        status: 503,
        json: { error: "Could not list accounts" },
      }),
    { times: 1 },
  );
  await directory.fill("TEAM_");
  await admin.getByRole("button", { name: "Retry", exact: true }).click();
  await admin.getByText("Page 1 of 2").waitFor();
  assert.equal(await names.count(), 10);
  assert.equal(await names.first().innerText(), "team_21");
  await capture(admin, "account-search");
  await admin.getByLabel("Next accounts").click();
  await admin.getByText("Page 2 of 2").waitFor();
  assert.equal(await names.count(), 2);
  assert.ok(await admin.getByLabel("Next accounts").isDisabled());
  await admin.getByLabel("Previous accounts").click();
  await admin.getByText("Page 1 of 2").waitFor();
  await sort.selectOption("name");
  await admin.getByText("team_10", { exact: true }).waitFor();
  assert.equal(await names.first().innerText(), "team_10");
  await filter.selectOption("disabled");
  await admin.getByText("1 account", { exact: true }).waitFor();
  assert.equal(await names.first().innerText(), "team_11");
  await admin.getByRole("button", { name: "Manage team_11" }).click();
  await admin.getByRole("button", { name: "Enable", exact: true }).click();
  await admin.getByText("No matching accounts.").waitFor();
  assert.equal(
    await filter.locator('option[value="restricted"],option[value="locked"]').count(),
    0,
  );
  await filter.selectOption("enabled");
  await admin.getByText("team_12", { exact: true }).waitFor();
  await admin.getByRole("button", { name: "Clear filters" }).click();
  await admin.getByText("15 accounts", { exact: true }).waitFor();
  await admin.route(
    "**/api/overview",
    (route) => route.fulfill({ status: 503, json: { error: "Statistics unavailable" } }),
    { times: 1 },
  );
  await tools.click();
  await admin.getByRole("button", { name: "Overview", exact: true }).click();
  const overview = admin.getByRole("dialog", { name: "Server overview" });
  await overview.getByRole("button", { name: "Retry" }).click();
  const count = overview.locator("dl > div").filter({ hasText: "Accounts" }).locator("dd");
  await count.getByText("15", { exact: true }).waitFor();
  assert.ok(await overview.evaluate((dialog) => dialog.scrollWidth <= dialog.clientWidth));
  await capture(admin, "overview-mobile");
  await overview.getByText("Radio", { exact: true }).scrollIntoViewIfNeeded();
  await capture(admin, "overview-library");
  await admin.keyboard.press("Escape");
  await admin.getByRole("button", { name: "Overview", exact: true }).click();
  await count.getByText("15", { exact: true }).waitFor();
  assert.equal(await overview.evaluate((dialog) => dialog.scrollTop), 0);
  await admin.route(
    "**/api/overview",
    (route) => route.fulfill({ status: 503, json: { error: "Statistics unavailable" } }),
    { times: 1 },
  );
  await overview.getByRole("button", { name: "Refresh" }).click();
  await overview.getByText(/Showing previous readings/).waitFor();
  assert.equal(await count.innerText(), "15");
  await db.query("INSERT INTO accounts(username,password) VALUES('team_22','unused')");
  await overview.getByRole("button", { name: "Retry" }).click();
  await count.getByText("16", { exact: true }).waitFor();
  await admin.setViewportSize({ width: 1280, height: 800 });
  await capture(admin, "overview");
  // Index jobs can outlive the upgrade. Feed two active readings and a
  // finished one, then verify neither idle nor closed views keep polling.
  let overviewReads = 0;
  await admin.route("**/api/overview", async (route) => {
    const response = await route.fetch();
    const json = await response.json();
    delete json.libraryUpgrade;
    json.libraryImports.pendingIndexes = [2, 1, 0, 2][overviewReads++] ?? 0;
    await route.fulfill({ response, json });
  });
  const indexing = overview
    .locator("dl > div")
    .filter({ hasText: "Catalogs indexing" })
    .locator("dd");
  await overview.getByRole("button", { name: "Refresh" }).click();
  for (const n of ["2", "1", "0"])
    await indexing.getByText(n, { exact: true }).waitFor({ timeout: 10000 });
  await admin.waitForTimeout(5200);
  assert.equal(overviewReads, 3);
  await overview.getByRole("button", { name: "Refresh" }).click();
  await indexing.getByText("2", { exact: true }).waitFor();
  await overview.getByLabel("Close overview").click();
  await admin.waitForTimeout(5200);
  assert.equal(overviewReads, 4);
  await admin.unroute("**/api/overview");
  await admin.mouse.move(0, 0);
  await capture(admin, "directory");
  await admin.getByRole("button", { name: "Profiles", exact: true }).click();
  await admin.getByRole("button", { name: "Add profile" }).click();

  await family.locator("input[name=name]").fill("Kids");
  await family.locator("input[name=pin]").fill("0432");
  await family.getByRole("button", { name: "Create profile" }).click();
  await family.getByText("Who has access?").waitFor();
  assert.equal(await family.locator("input[name=watch]:checked").count(), 0);
  await capture(admin, "profiles");
  const guestGrant = family.locator("form.grant").filter({ hasText: "guest" });
  await guestGrant.getByLabel("Watch", { exact: true }).check();
  await guestGrant.getByRole("button", { name: "Apply", exact: true }).click();
  await family.getByText("Access updated").waitFor();
  await guest.getByRole("button", { name: "Retry" }).click();
  await guest.getByRole("button", { name: "Kids" }).click();
  await guest.getByLabel("PIN for Kids").fill("0432");
  await guest.getByRole("button", { name: "Unlock" }).click();
  await guest.locator(".profile-identity").waitFor();
  assert.equal(await guest.getByLabel("Playlist file").count(), 0);
  await guest.context().close();
  const ownerGrant = family
    .locator("form")
    .filter({ has: admin.getByText("owner", { exact: true }) });
  assert.ok(await ownerGrant.getByLabel("Manage sources").isDisabled());
  await ownerGrant.getByLabel("Watch", { exact: true }).check();
  assert.ok(await ownerGrant.getByLabel("Manage sources").isEnabled());
  await ownerGrant.getByRole("button", { name: "Apply", exact: true }).click();
  await family.getByText("Access updated").waitFor();
  await family.getByRole("button", { name: "Settings", exact: true }).click();
  await family.getByRole("button", { name: "Apply setting" }).waitFor();
  await family.getByLabel("Setting", { exact: true }).selectOption("navigation");
  await family.getByRole("button", { name: "Add tab" }).click();
  await family.getByLabel("Title", { exact: true }).fill("My tab");
  await family.getByRole("button", { name: "Earlier", exact: true }).click();
  await family.getByText("My tab", { exact: true }).first().waitFor();
  await capture(admin, "navigation-editor");
  await admin.route("**/admin/setting-sources?profile=*", (route) =>
    route.fulfill({
      json: [
        { label: "Studio", order: "SERVER:connection-12" },
        { label: "Cinema", order: "PLAYLIST:connection-13" },
        { label: "Captions", addon: 14 },
      ],
    }),
  );
  await admin.route("**/admin/setting-sources/14", (route) =>
    route.fulfill({ json: { movie: false, series: false, meta: false } }),
  );
  await family.getByLabel("Setting", { exact: true }).selectOption("sourceOrder");
  const add = family.getByLabel("Add a source");
  await add.selectOption({ label: "Studio" });
  await add.selectOption({ label: "Cinema" });
  await family.getByRole("button", { name: "Move Cinema up" }).click();
  await family.getByText("Checking provider support…").waitFor({ state: "hidden" });
  assert.equal(await add.isDisabled(), true);
  await capture(admin, "source-order");
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  await family.getByText("Cinema → Studio", { exact: true }).first().waitFor();
  await admin.unroute("**/admin/setting-sources?profile=*");
  await admin.unroute("**/admin/setting-sources/14");
  await family.getByLabel("Setting", { exact: true }).selectOption("sourceMode");
  await family.locator("#policy-value").selectOption({ label: "Best match" });
  if (process.env.NUVORA_SCREENSHOTS)
    await family
      .locator("form")
      .filter({ has: admin.locator("#policy-value") })
      .screenshot({
        animations: "disabled",
        path: join(process.env.NUVORA_SCREENSHOTS, "dashboard-source-policy.png"),
      });
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  await family.getByText("Best match", { exact: true }).first().waitFor();
  await family.getByLabel("Setting", { exact: true }).selectOption("sourceReleaseOrder");
  await family.getByRole("button", { name: "WEB-DL", exact: true }).waitFor();
  assert.equal(await family.getByRole("button", { name: "Remux", exact: true }).count(), 0);
  await family.getByLabel("Setting", { exact: true }).selectOption("sourceIncludeRemux");
  await family.locator("#policy-value").selectOption("true");
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  await family.getByLabel("Setting", { exact: true }).selectOption("sourceReleaseOrder");
  await family.getByRole("button", { name: "Remux", exact: true }).click();
  await family.getByRole("button", { name: "Later", exact: true }).click();
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  await family.getByLabel("Setting", { exact: true }).selectOption("sourceMaxGB");
  await family.locator("#policy-value").fill("2.75");
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  await family.getByText("2.75 GB", { exact: true }).first().waitFor();
  await family.getByLabel("Setting", { exact: true }).selectOption("metadataProvider");
  assert.equal(await family.getByLabel("Title details from").inputValue(), "cinemeta");
  await family.getByLabel("Setting", { exact: true }).selectOption("skipIntro");
  assert.equal(await family.locator("#policy-value").inputValue(), JSON.stringify("AUTO"));
  await family.getByLabel("Setting", { exact: true }).selectOption("decoder");
  await family.locator("#policy-value").selectOption({ label: "AUTO" });
  await family.getByRole("button", { name: "Apply setting" }).click();
  await family.getByText("Setting updated").waitFor();
  await family.getByRole("button", { name: "Close", exact: true }).click();
  await admin.getByRole("button", { name: "Connections", exact: true }).click();
  await appearance.click();
  assert.equal(await dashboardClock.inputValue(), "24-hour");
  await dashboardClock.selectOption("AM/PM");
  await capture(admin, "dashboard-appearance");
  await admin.keyboard.press("Escape");
  assert.equal(await admin.evaluate(() => localStorage.getItem("nuvora.dashboard.clock")), "AM/PM");
  const services = admin.getByRole("dialog", { name: "Connections" });
  await admin.getByRole("button", { name: "Add connection" }).click();
  const provider = services.getByLabel("Provider");
  await services.getByText("Import content").waitFor();
  await services.getByText("Refresh schedule", { exact: true }).click();
  const scheduleEditor = services.locator(".schedule-editor").first();
  const mainRule = scheduleEditor.locator(".cron-rule").first();
  assert.equal(await scheduleEditor.getByLabel("Repeat").count(), 0);
  const enabled = scheduleEditor.getByRole("checkbox", { name: "Automatic refresh" });
  await enabled.uncheck();
  assert.equal(await services.locator("[name=hours]").inputValue(), "0");
  assert.equal(await services.locator("[name=schedule]").inputValue(), "");
  await enabled.check();
  await pickValue(mainRule, 1, 16);
  await pickValue(mainRule, 0, 15);
  await pickDays(mainRule, "Weekdays");
  await scheduleEditor.getByRole("button", { name: "Add rule" }).click();
  const additional = scheduleEditor.locator(".cron-rule").last();
  await pickValue(additional, 1, 9);
  await pickValue(additional, 0, 30);
  await pickDays(additional, "Weekends");
  assert.deepEqual(JSON.parse(await services.locator("[name=schedule]").inputValue()).rules, [
    "15 16 * * 1,2,3,4,5",
    "30 9 * * 0,6",
  ]);
  assert.equal(await scheduleEditor.locator(".cron-preview span").count(), 3);
  await scheduleEditor.getByText("At 4:15 PM on weekdays", { exact: false }).waitFor();
  const editorViewport = admin.viewportSize()!;
  await admin.setViewportSize({ width: editorViewport.width, height: 1180 });
  await services
    .locator(".refresh-settings")
    .evaluate((el) => el.scrollIntoView({ block: "center" }));
  await capture(admin, "refresh-editor");
  await admin.setViewportSize(editorViewport);
  await provider.selectOption("webdav");
  assert.equal(await services.getByLabel("Routing").count(), 0);
  assert.equal(await services.locator("[name=key]").count(), 0);
  await services.getByLabel("WebDAV directory URL", { exact: true }).waitFor();
  await provider.selectOption("xtream");
  await services.getByLabel("Username", { exact: true }).fill("portal-user");
  assert.equal(await services.locator("[name=password]").getAttribute("required"), "");
  await services.getByLabel("XMLTV guide override (optional)", { exact: true }).waitFor();
  await provider.selectOption("plex");
  const advanced = services.getByLabel("Advanced · use an existing token");
  assert.equal(await services.locator("[name=key]").count(), 0);
  await services.getByRole("button", { name: "Sign in with Plex" }).click();
  await services.getByText("C7VF").waitFor();
  await services.getByRole("button", { name: "Check for servers" }).click();
  await services.locator("[name=plexSelection]").selectOption({ index: 1 });
  await capture(admin, "plex-linked");
  await advanced.check();
  await services.getByLabel("Plex token", { exact: true }).waitFor();
  assert.equal(await services.locator("[name=username]").count(), 0);
  await provider.selectOption("emby");
  await services.getByLabel("Username", { exact: true }).fill("member");
  await services.getByLabel("Password", { exact: true }).waitFor();
  await advanced.check();
  await services.getByLabel("Emby media user ID", { exact: true }).waitFor();
  await services.getByLabel("Emby access token", { exact: true }).waitFor();
  for (const [kind, label] of Object.entries({
    tvdb: "TheTVDB v4 API key",
    imdb: "Gateway bearer token",
    omdb: "OMDb API key",
    fanart: "Fanart.tv project API key",
    alldebrid: "AllDebrid API key",
    torbox: "TorBox API key",
    premiumize: "Premiumize API key",
  })) {
    await provider.selectOption(kind);
    await services.getByLabel(label, { exact: true }).waitFor();
    assert.equal(await services.locator("[name=guide]").count(), 0);
    if (["tvdb", "imdb", "omdb", "fanart"].includes(kind))
      assert.equal(await services.locator("[name=capacity], [name=hours]").count(), 0);
  }
  await provider.selectOption("metadata");
  await services.getByLabel("TMDB API read access token", { exact: true }).waitFor();
  assert.equal(
    await services.locator("input[name=url]").inputValue(),
    "https://api.themoviedb.org",
  );
  assert.equal(await services.locator("[name=capacity], [name=hours], [name=guide]").count(), 0);
  await provider.selectOption("debrid");
  await services.getByLabel("Real-Debrid API token", { exact: true }).fill("test");
  await services.getByLabel("Downloads service").selectOption("custom");
  assert.equal(
    await services.getByLabel("Feed bearer token (optional)", { exact: true }).inputValue(),
    "",
  );
  await services.getByLabel("Downloads feed URL", { exact: true }).waitFor();
  await provider.selectOption("addon");
  await services
    .getByLabel("Manifest URL", { exact: true })
    .fill("https://test.invalid/manifest.json");
  await admin.route(
    "**/api/admin/connections/inspect-addon",
    (route) =>
      route.fulfill({
        json: {
          name: "Cinema",
          types: ["movie", "series"],
          resources: ["stream", "meta", "subtitles"],
          catalogs: [
            { name: "New releases", id: "films", type: "movie" },
            { name: "Popular", id: "shows", type: "series" },
          ],
        },
      }),
    { times: 1 },
  );
  await services.getByRole("button", { name: "Review addon features" }).click();
  await services.getByLabel("Movie streams").uncheck();
  await services.locator(".addon-review").evaluate((el) => el.scrollIntoView({ block: "center" }));
  await capture(admin, "addon-features");
  await services.getByText("Routing and network", { exact: false }).click();
  await services.getByLabel("Routing").selectOption("direct");
  assert.equal(await services.locator("[name=key]").count(), 0);
  await provider.selectOption("stalker");
  assert.equal(
    await services.locator("[name=username],[name=password],[name=key],[name=capacity]").count(),
    0,
  );
  await services.getByLabel("Connection name", { exact: true }).fill("Portal test");
  const portal = services.getByLabel("Portal URL", { exact: true });
  await portal.fill("http://tv.invalid/portal.php");
  const httpWarning = services.getByText(/Unencrypted HTTP/);
  await httpWarning.waitFor();
  await portal.fill("https://tv.invalid/c/");
  await httpWarning.waitFor({ state: "hidden" });
  await services.getByLabel("Registered MAC address", { exact: true }).fill("02:00:00:00:01:02");
  const mac = services.getByLabel("Registered MAC address", { exact: true });
  assert.equal(await mac.getAttribute("type"), "password");
  await services.getByRole("button", { name: "Show Registered MAC address" }).click();
  assert.equal(await mac.getAttribute("type"), "text");
  await services.getByRole("button", { name: "Hide Registered MAC address" }).click();
  await services.getByRole("button", { name: "Save connection" }).click();
  await services.getByText("Use the full portal URL", { exact: false }).waitFor();
  await services.getByLabel("Portal URL", { exact: true }).fill("https://tv.invalid/portal.php");
  await services
    .getByLabel("XMLTV guide URL (optional)", { exact: true })
    .fill("https://tv.invalid/guide.xml");
  await services.getByText("Refresh schedule", { exact: true }).click();
  const librarySchedule = services.locator(".schedule-editor").first();
  const libraryRule = librarySchedule.locator(".cron-rule").first();
  await pickValue(libraryRule, 2, 31);
  await pickValue(libraryRule, 3, 2);
  await librarySchedule
    .locator("small[role=alert]")
    .filter({ hasText: /day does not exist/ })
    .waitFor();
  assert.equal(
    await librarySchedule
      .getByLabel("Time zone")
      .evaluate((e) => (e as HTMLSelectElement).checkValidity()),
    false,
  );
  await (await field(libraryRule, 2)).getByRole("button", { name: "Any", exact: true }).click();
  await (await field(libraryRule, 3)).getByRole("button", { name: "Any", exact: true }).click();
  const minuteField = await field(libraryRule, 0);
  await minuteField.getByRole("button", { name: "Range or step" }).click();
  await minuteField.getByRole("combobox", { name: "Step", exact: true }).selectOption("20");
  const hourField = await field(libraryRule, 1);
  await hourField.getByRole("button", { name: "Range or step" }).click();
  await hourField.getByRole("combobox", { name: "From", exact: true }).selectOption("7");
  await hourField.getByRole("combobox", { name: "Through", exact: true }).selectOption("18");
  await pickDays(libraryRule, "Weekdays");
  assert.equal(await libraryRule.locator("code").innerText(), "*/20 7-18 * * 1,2,3,4,5");
  await field(libraryRule, 0);
  await librarySchedule.getByText("Every 20 minutes from 7:00 AM to 6:40 PM on weekdays").waitFor();
  await librarySchedule.getByText(/Next runs/).waitFor();
  await librarySchedule.evaluate((el) => el.scrollIntoView({ block: "center" }));
  await capture(admin, "cron-editor");
  await admin.setViewportSize({ width: 375, height: 812 });
  await librarySchedule.evaluate((el) => el.scrollIntoView({ block: "center" }));
  await capture(admin, "cron-mobile");
  assert.ok(await services.evaluate((el) => el.scrollWidth <= el.clientWidth));
  await admin.setViewportSize(editorViewport);
  await libraryRule.getByRole("button", { name: "Edit cron expression" }).click();
  const expression = libraryRule.getByRole("textbox", { name: "Cron expression" });
  await expression.fill("0 8 31 FEB *");
  await librarySchedule.locator("small[role=alert]").waitFor();
  await expression.fill("*/");
  await librarySchedule.getByRole("checkbox", { name: "Automatic refresh" }).uncheck();
  await librarySchedule.getByRole("checkbox", { name: "Automatic refresh" }).check();
  assert.equal(await expression.inputValue(), "*/");
  const zone = librarySchedule.getByRole("combobox", { name: "Time zone" });
  const local = await zone.inputValue();
  await zone.selectOption("America/New_York");
  await expression.fill("0 2 8-14 MAR */7");
  await librarySchedule.getByText(/No runs in this time zone/).waitFor();
  await zone.selectOption(local);
  await expression.fill("*/20 7-18 * * MON-FRI");
  await libraryRule.getByRole("button", { name: "Done" }).click();
  const guideSchedule = services.getByRole("group", { name: "Programme guide" });
  const guideRule = guideSchedule.locator(".cron-rule").first();
  await pickValue(guideRule, 0, 5);
  const hours = await field(guideRule, 1);
  await hours.getByRole("button", { name: "Pick several" }).click();
  await hours.getByRole("button", { name: "5 AM", exact: true }).click();
  await hours.getByRole("button", { name: "3 AM", exact: true }).click();
  await hours.getByRole("button", { name: "6 AM", exact: true }).click();
  await pickDays(guideRule, "Weekdays");
  await guideSchedule.getByRole("button", { name: "Add rule" }).click();
  await pickDays(guideSchedule.locator(".cron-rule").last(), "Weekends");
  await services.getByRole("button", { name: "Save connection" }).click();
  await services.getByText("Connection saved").waitFor();
  assert.equal(await firstSource.count(), 0);
  await services.getByText("Reveal stored credentials").click();
  await services.getByLabel("Confirm administrator password").fill(password);
  await services.getByRole("button", { name: "Reveal for 30 seconds" }).click();
  await services.getByText("02:00:00:00:01:02", { exact: true }).waitFor();
  await services.getByText("Reveal stored credentials").click();
  await services.getByText("02:00:00:00:01:02", { exact: true }).waitFor({ state: "detached" });
  // A response from a closed disclosure must never populate a reopened one.
  const credentials = services.getByText("Reveal stored credentials");
  const confirm = services.getByLabel("Confirm administrator password");
  await credentials.click();
  await confirm.fill(password);
  const revealPath = "**/api/admin/connections/*/reveal";
  const pendingReveal = admin.waitForRequest(revealPath);
  const finishReveal = Promise.withResolvers<void>();
  await admin.route(
    revealPath,
    async (route) => {
      await finishReveal.promise;
      await route.fulfill({ json: { mac: "02:00:00:00:01:02" } });
    },
    { times: 1 },
  );
  await services.getByRole("button", { name: "Reveal for 30 seconds" }).click();
  await pendingReveal;
  await credentials.click();
  finishReveal.resolve();
  await services.getByText("Working…", { exact: true }).waitFor({ state: "hidden" });
  await credentials.click();
  await confirm.waitFor();
  assert.equal(await services.getByText("02:00:00:00:01:02", { exact: true }).count(), 0);
  await confirm.fill("discard on close");
  await credentials.click();
  await confirm.waitFor({ state: "hidden" });
  await credentials.click();
  assert.equal(await confirm.inputValue(), "");
  await credentials.click();
  await services.getByRole("button", { name: "Edit connection" }).click();
  assert.equal(await services.locator("[name=mac]").count(), 0);
  await services.getByText("Refresh schedule", { exact: true }).click();
  assert.equal(await libraryRule.locator("code").innerText(), "*/20 7-18 * * MON-FRI");
  assert.deepEqual(await guideSchedule.locator(".cron-rule code").allInnerTexts(), [
    "5 5,6 * * 1,2,3,4,5",
    "0 18 * * 0,6",
  ]);
  await services.getByLabel("Replace address and credentials", { exact: true }).check();
  assert.equal(
    await services.getByLabel("Registered MAC address", { exact: true }).inputValue(),
    "",
  );
  await services.getByRole("button", { name: "Close", exact: true }).click();
  await admin.getByRole("button", { name: "Add connection" }).click();
  await provider.selectOption("stalker");
  await capture(admin, "portal");
  await admin.setViewportSize({ width: 375, height: 720 });
  await capture(admin, "portal-mobile");
  assert.ok(await services.evaluate((el) => el.scrollWidth <= el.clientWidth));
  await admin.setViewportSize({ width: 1280, height: 800 });
  await provider.selectOption("jellyfin");
  await services.getByLabel("Password", { exact: true }).waitFor();
  await capture(admin, "media-password");
  await advanced.check();
  await services.getByLabel("Jellyfin media user ID", { exact: true }).waitFor();
  await services.getByText("Routing and network", { exact: false }).click();
  await services.getByLabel("Routing").selectOption({ label: "Server-managed" });
  assert.equal(await services.getByLabel("Routing").inputValue(), "api");
  await services.getByText(/Each device streams video directly from the provider/).waitFor();
  await services.getByLabel(/I allow playback/).waitFor();
  await provider.selectOption("m3u");
  assert.equal(await services.getByLabel("Routing").inputValue(), "full");
  assert.equal(await services.getByLabel(/I allow playback/).count(), 0);
  await services.getByLabel("XMLTV guide URL (optional)", { exact: true }).waitFor();
  await capture(admin, "connections");
  await admin.setViewportSize({ width: 375, height: 720 });
  await capture(admin, "connection-mobile");
  assert.ok(await services.evaluate((el) => el.scrollWidth <= el.clientWidth));
  await services.getByLabel("Kids", { exact: true }).check();
  await services.locator("input[name=label]").fill("Family guide");
  await services.locator("input[name=url]").fill("https://example.invalid/fixture");
  await services.getByRole("button", { name: "Save connection" }).click();
  await services.getByText("Connection saved").waitFor();
  await services.getByRole("button", { name: "Refresh now" }).click();
  await services.getByRole("button", { name: "Close", exact: true }).click();
  await admin.getByLabel("Search connections").fill("missing");
  await admin.getByText("No matches. Try another name.").waitFor();
  await admin.getByLabel("Search connections").fill("guide");
  await admin.getByRole("button", { name: "Manage Family guide" }).click();
  await services.getByRole("button", { name: "Retry refresh" }).waitFor();
  const completedTime = services
    .locator(".refresh-time")
    .filter({ hasText: /^Finished / })
    .locator("time");
  const scheduledTime = services
    .locator(".refresh-time")
    .filter({ hasText: /^Next library refresh/ })
    .locator("time");
  assert.match(await completedTime.innerText(), /^Today at /);
  assert.match(await completedTime.innerText(), / (AM|PM)$/);
  assert.equal(
    await completedTime.evaluate((el) => el.closest("summary,details,button,[title]")),
    null,
  );
  const finishedAt = await completedTime.getAttribute("datetime");
  const nextRunAt = await scheduledTime.getAttribute("datetime");
  assert.ok(finishedAt && nextRunAt && Date.parse(nextRunAt) > Date.parse(finishedAt));
  assert.ok(await services.evaluate((el) => el.scrollWidth <= el.clientWidth));
  await capture(admin, "refresh-times-mobile");
  await services.getByRole("button", { name: "Close", exact: true }).click();
  const openOverview = admin.getByRole("button", { name: "Overview", exact: true });
  if (!(await openOverview.isVisible())) await tools.click();
  await appearance.click();
  await dashboardClock.selectOption("24-hour");
  await admin.keyboard.press("Escape");
  await openOverview.click();
  const activity = overview
    .locator("div")
    .filter({
      has: admin.getByRole("heading", { name: "Family guide" }),
    })
    .last();
  assert.equal(
    await activity
      .locator(".refresh-time")
      .filter({ hasText: /^Finished / })
      .locator("time")
      .getAttribute("datetime"),
    finishedAt,
  );
  assert.equal(
    await activity
      .locator(".refresh-time")
      .filter({ hasText: /^Next library refresh/ })
      .locator("time")
      .getAttribute("datetime"),
    nextRunAt,
  );
  assert.ok(await overview.evaluate((dialog) => dialog.scrollWidth <= dialog.clientWidth));
  assert.match(await activity.locator(".refresh-time time").first().innerText(), /at \d{2}:\d{2}$/);
  await capture(admin, "refresh-overview-mobile");
  await admin.keyboard.press("Escape");
  await admin.getByRole("button", { name: "Manage Family guide" }).click();
  await services.getByRole("button", { name: "Edit connection" }).click();
  assert.equal(await services.locator("input[name=url]").count(), 0);
  assert.ok(await services.getByLabel("Kids", { exact: true }).isChecked());
  await services.getByLabel("Kids", { exact: true }).uncheck();
  admin.once("dialog", (d) => d.dismiss());
  await services.getByRole("button", { name: "Save connection" }).click();
  await services.getByRole("button", { name: "Cancel" }).click();
  await services.getByText("Kids", { exact: true }).waitFor();
  await services.getByRole("button", { name: "Edit connection" }).click();
  const allProfiles = services.getByLabel("All current and future profiles");
  await allProfiles.check();
  assert.ok(await services.getByLabel("Kids", { exact: true }).isHidden());
  await services.getByRole("button", { name: "Save connection" }).click();
  await services.getByText("Connection saved").waitFor();
  await services.getByText("All current and future profiles", { exact: true }).waitFor();
  await services.getByRole("button", { name: "Edit connection" }).click();
  assert.ok(await allProfiles.isChecked());
  await admin.keyboard.press("Escape");
  await usersPage.click();
  await admin.getByRole("button", { name: "Add user" }).click();
  await admin.getByLabel("Kids · PIN required").check();
  await admin.getByLabel("viewer", { exact: true }).check();
  await admin.getByLabel("Create a new profile").check();
  await account(admin, "temporary", "Create user");
  await admin.getByRole("button", { name: "Devices for temporary" }).waitFor();
  const shared = await open();
  await account(shared, "temporary", "Sign in");
  for (const name of ["Kids", "viewer", "temporary"])
    await shared.getByRole("button", { name, exact: true }).waitFor();
  assert.equal(await shared.getByRole("button", { name: "owner", exact: true }).count(), 0);
  await capture(shared, "viewer-picker");
  await shared.getByRole("button", { name: "Kids", exact: true }).click();
  await shared.getByLabel("PIN for Kids").waitFor();
  await shared.getByRole("button", { name: "Cancel" }).click();
  assert.equal(await shared.getByLabel("PIN for Kids").count(), 0);
  await shared.context().close();
  const deleteUser = admin.getByRole("button", { name: "Delete user", exact: true });
  admin.once("dialog", (d) => d.dismiss());
  await deleteUser.click();
  admin.once("dialog", (d) => d.accept());
  await deleteUser.click();
  await admin.getByRole("button", { name: "Manage temporary" }).waitFor({ state: "detached" });
  await profilesPage.click();
  await admin.getByLabel("Search profiles").fill("temporary");
  const kept = admin.getByRole("button", { name: "Manage temporary" });
  await kept.click();
  admin.once("dialog", (d) => d.accept());
  await family.getByRole("button", { name: "Delete profile" }).click();
  await kept.waitFor({ state: "detached" });
  await usersPage.click();
  await admin.getByRole("button", { name: "Profiles", exact: true }).click();
  await admin.getByLabel("Search profiles").fill("kids");
  await admin.getByRole("button", { name: "Manage Kids" }).click();
  await family.getByLabel("Replace PIN").waitFor();
  await admin.keyboard.press("Escape");
  await admin.setViewportSize({ width: 1280, height: 800 });
  await admin.reload();
  await usersPage.waitFor();
  await noLibrary(admin);
  await admin.getByRole("button", { name: "My profile" }).click();
  await admin.getByRole("button", { name: "Kids" }).click();
  await admin.locator("input[name=pin]").fill("0432");
  await admin.getByRole("button", { name: "Unlock" }).click();
  await admin.getByRole("button", { name: "Switch profile" }).waitFor();
  await admin.reload();
  await usersPage.waitFor();
  await admin.getByRole("button", { name: "My profile" }).click();
  await admin.getByText("Choose a profile").waitFor();
  await first.getByRole("button", { name: "Sign out", exact: true }).click();
  await first.getByText("Welcome back", { exact: true }).waitFor();
  assert.ok(!(await context.cookies()).some((c) => c.name.startsWith("nuvora")));
  assert.deepEqual(errors, []);
  console.log(
    "Verified administrator setup, manual and QR pairing, account policy, scheduled refreshes and backups, test-only playback fixtures for favorites, HLS and WebM decode, resume, playback limits and remote stop across two browser profiles, password reset, member device revocation, audit history, template application, account search, server statistics and sign-in.",
  );
} finally {
  await browser.close();
  await candidate?.close();
  await db.close();
  await rm(root, { recursive: true, force: true });
}
