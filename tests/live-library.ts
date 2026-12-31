// Exercise the actual loopback service through its API. Never log payloads,
// exception messages, cookies, connection metadata or individual titles.
import { fstatSync, readFileSync } from "node:fs";
import { lstat, readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";
import { z } from "zod";

const picker = process.argv[2] === "--picker";
const home = join(homedir(), ".local/share/nuvora-shield-test");
const login = z.object({ username: z.string().min(3), password: z.string().min(12) });
const credentials = z.object({
  admin: login,
  member: login.extend({ profile: z.string().min(1), pin: z.string().regex(/^\d{4,6}$/) }),
});
const count = z.number().int().nonnegative();
const entries = z.object({ items: z.array(z.object({ id: count })) });
const version = z.object({
  id: count,
  title: z.string(),
  provider: z.string().nullish(),
  mode: z.string().nullish(),
  playlist: count,
  season: z.number().int().nullish(),
  episode: z.number().int().nullish(),
});
let step = "private account configuration";
let cookie = "";

async function request(path: string, data?: object, token = cookie) {
  const res = await fetch(`http://127.0.0.1:18787/api/${path}`, {
    method: data ? "POST" : "GET",
    headers: {
      "X-Nuvora": "1",
      "User-Agent": "Nuvora local library checks",
      "Content-Type": "application/json",
      cookie: token,
    },
    body: data ? JSON.stringify(data) : undefined,
    signal: AbortSignal.timeout(path.endsWith("/refresh") ? 300000 : picker ? 45000 : 15000),
    redirect: "error",
  });
  if (!res.ok) {
    if (
      path.startsWith("library?") &&
      res.status === 503 &&
      res.headers.get("x-nuvora-error") === "SEARCH_INDEXING"
    ) {
      return null;
    }
    step += ` (HTTP ${res.status})`;
    throw Error();
  }
  if (path === "login") {
    cookie = res.headers
      .getSetCookie()
      .map((c) => c.split(";")[0])
      .join("; ");
    if (!cookie) throw Error();
  }
  return res.status === 204 ? null : ((await res.json()) as unknown);
}

async function session(user: z.infer<typeof login>, admin: boolean, run: () => Promise<void>) {
  step = admin ? "administrator login" : "member login";
  try {
    const me = z.object({ admin: z.boolean() }).parse(await request("login", login.parse(user)));
    if (me.admin !== admin) throw Error();
    await run();
  } finally {
    if (cookie) await request("logout", {});
    cookie = "";
  }
}

// Invoked only on an explicitly prepared first start. Resume a partially
// completed setup without resetting credentials or replacing any accounts.
async function provision(accounts: z.infer<typeof credentials>, setupRequired: boolean) {
  step = "initial account setup";
  await lstat(join(home, "provision.pending"));
  if (setupRequired) {
    const code = (await readFile(join(home, "setup.key"), "utf8")).trim();
    await request("setup", { ...accounts.admin, code });
  }
  await session(accounts.admin, true, async () => {
    step = "member setup";
    const users = z.array(z.object({ username: z.string() })).parse(await request("users"));
    const { username, password, pin, profile } = accounts.member;
    if (!users.some((u) => u.username === username.toLowerCase())) {
      await request("users", { username, password, newProfile: { name: profile, pin } });
    }
  });
}

async function catalog(kind: "vod" | "episode", refresh?: () => Promise<unknown>) {
  step = "catalog browse";
  const start = performance.now();
  const page = entries.parse(await request(`library?kind=${kind}`));
  console.log(
    kind,
    "first page",
    page.items.length,
    "rows in",
    Math.round(performance.now() - start),
    "ms",
  );
  if (!page.items.length) return;
  step = "picker sample";
  const items = z
    .object({ items: z.array(version) })
    .parse(await request(`library/versions?after=0&kind=${kind}`)).items;
  const term = items[0]?.title.match(/[\p{L}\p{N}]{4,32}/u)?.[0];
  if (term) {
    step = "library search";
    const began = performance.now();
    const found = await request(`library?kind=${kind}&q=${encodeURIComponent(term)}`);
    if (found === null) console.log(kind, "search indexing");
    else
      console.log(
        kind,
        "search",
        entries.parse(found).items.length,
        "rows in",
        Math.round(performance.now() - began),
        "ms",
      );
  }
  for (const item of items) {
    if (item.mode === "direct") continue;
    const provider = (item.provider?.toLowerCase().replace(/^imdb:/, "") ?? "").replace(
      /:(\d{1,4}):(\d{1,5})$/,
      (_, season, episode) => `:${Number(season)}:${Number(episode)}`,
    );
    const external =
      /^(?:tt\d{7,10}|tvdb:[1-9]\d{0,8})$/.test(provider) ||
      (kind === "vod"
        ? /^tmdb:[1-9]\d{0,8}$/.test(provider)
        : /^(?:tt\d{7,10}|tmdb:[1-9]\d{0,8}):\d{1,4}:\d{1,5}$/.test(provider));
    if (!item.title.trim() || item.title.length > 512) continue;
    const episode =
      kind === "episode" ? /^(.+?)\s+S(\d{1,4})[ ._-]*E(\d{1,5})(?!\d)/i.exec(item.title) : null;
    const season = episode ? Number(episode[2]) : item.season;
    const number = episode ? Number(episode[3]) : item.episode;
    const title = episode?.[1] ?? item.title;
    const dated = /^(.+) \(((?:18[89]|19\d|20\d)\d)\)$/.exec(title);
    if (!external && (/[[{]/.test(item.title) || !(dated || episode))) continue;
    if (
      kind === "episode" &&
      (season == null ||
        season < 0 ||
        season > 9999 ||
        number == null ||
        number < 0 ||
        number > 99999)
    )
      continue;
    step = "exact picker";
    const began = performance.now();
    const query = {
      kind,
      playlist: item.playlist,
      title: dated?.[1] ?? title,
      year: dated ? Number(dated[2]) : undefined,
      providers: external ? [provider] : [],
      ...(kind === "episode" && { season, episode: number }),
    };
    const result = entries.parse(await request("library/matches", query));
    console.log(
      kind,
      "picker",
      result.items.length,
      "matches in",
      Math.round(performance.now() - began),
      "ms",
    );
    if (!result.items.some((m) => m.id === item.id)) throw Error();
    if (picker) {
      const { measure } = await import("./live-picker.ts");
      await measure(request, query, item.id, kind, refresh);
    }
    return;
  }
  console.log(kind, "picker skipped. No suitable sample on the first page.");
}

async function main() {
  // The launcher opens this descriptor only after checking the listening process.
  const info = fstatSync(3);
  if (!info.isFile() || info.uid !== process.getuid?.() || info.mode & 0o077) throw Error();
  const accounts = credentials.parse(JSON.parse(readFileSync(3, "utf8")));
  step = "server status";
  const status = z.object({ setupRequired: z.boolean() }).parse(await request("status"));
  if (process.argv[2] === "--provision") await provision(accounts, status.setupRequired);
  else if (status.setupRequired) throw Error();
  const member = (adminCookie = "") =>
    session(accounts.member, false, async () => {
      step = "profile unlock";
      const profiles = z
        .array(z.object({ id: count, name: z.string(), protected: z.boolean() }))
        .parse(await request("profiles"));
      const selected = profiles.find((p) => p.name === accounts.member.profile);
      if (!selected?.protected) throw Error();
      const unlocked = z
        .object({ profileId: count })
        .parse(await request(`profiles/${selected.id}/unlock`, { pin: accounts.member.pin }));
      if (unlocked.profileId !== selected.id) throw Error();
      step = "profile library";
      const lists = z.array(z.unknown()).parse(await request("profile-playlists?picker=1"));
      console.log("PIN verified. Assigned playlists", lists.length);
      let refreshId: number | undefined;
      if (picker) {
        step = "Home reads";
        const homeTimes = [];
        for (let i = 0; i <= 30; i++) {
          const start = performance.now();
          z.object({ recent: z.array(z.unknown()).max(10) }).parse(await request("home"));
          if (i) homeTimes.push(performance.now() - start);
        }
        homeTimes.sort((a, b) => a - b);
        console.log(
          "Home warm",
          homeTimes.length,
          "p50 / p95 ms",
          homeTimes[14]?.toFixed(2),
          homeTimes[28]?.toFixed(2),
        );
        const { duplicatePicker } = await import("./live-picker.ts");
        step = "duplicate picker";
        await duplicatePicker(request, lists, process.argv.includes("--expand"));
        if (process.argv.includes("--refresh")) {
          refreshId =
            z
              .array(
                z.object({
                  enabled: z.boolean(),
                  connectionKind: z.string().nullish(),
                  connection: count.nullish(),
                }),
              )
              .parse(lists)
              .find((p) => p.enabled && p.connectionKind === "xtream" && p.connection)
              ?.connection ?? undefined;
          if (!refreshId) throw Error();
        }
      }
      await catalog(
        "vod",
        refreshId
          ? () => request("admin/connections/" + refreshId + "/refresh", {}, adminCookie)
          : undefined,
      );
      await catalog("episode");
    });
  await session(accounts.admin, true, async () => {
    step = "administrator overview";
    const overview = z
      .object({
        sourceChecks: z.record(z.string(), count).optional(),
        accounts: z.object({ total: count }),
        library: z.object({ live: count, vod: count, episode: count, radio: count }),
        libraryImports: z.object({ pendingIndexes: count }),
      })
      .parse(await request("overview"));
    const connections = z.array(z.unknown()).parse(await request("admin/connections"));
    console.log(
      "Accounts",
      overview.accounts.total,
      "connections",
      connections.length,
      "indexing",
      overview.libraryImports.pendingIndexes,
    );
    console.log("Library counts", overview.library);
    if (!picker) return;
    const before = overview.sourceChecks;
    if (!before) throw Error();
    const adminCookie = cookie;
    cookie = "";
    try {
      await member(adminCookie);
    } finally {
      cookie = adminCookie;
    }
    step = "picker counters";
    const after = z
      .object({ sourceChecks: z.record(z.string(), count) })
      .parse(await request("overview")).sourceChecks;
    console.log(
      "Picker counter deltas",
      Object.fromEntries(Object.entries(after).map(([k, v]) => [k, v - (before[k] ?? 0)])),
    );
  });
  if (!picker) await member();
  console.log("Live checks passed. Both test sessions signed out.");
}
try {
  await main();
} catch {
  console.error(`Local library check failed during ${step}. Private details suppressed.`);
  process.exitCode = 1;
}
