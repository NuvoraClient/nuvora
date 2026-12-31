import { setTimeout as sleep } from "node:timers/promises";
import { z } from "zod";

type Request = (path: string, data?: object, token?: string) => Promise<unknown>;
const shows = z.object({
  items: z.array(
    z.object({
      ref: z.string().regex(/^\d{1,15}$/),
      title: z.string(),
      provider: z.string().nullish(),
      expanded: z.boolean().optional(),
    }),
  ),
});
const matches = z.object({
  items: z.array(z.object({ id: z.number(), connectionKind: z.string().optional() })),
});

export async function measure(
  request: Request,
  query: object,
  id: number,
  kind: string,
  refresh?: () => Promise<unknown>,
) {
  let managed = false;
  const sample = async () => {
    const began = performance.now();
    const result = matches.parse(await request("library/matches", query));
    const matched = result.items.find((m) => m.id === id);
    if (!matched) throw Error();
    managed = ["xtream", "jellyfin", "emby", "plex"].includes(matched.connectionKind ?? "");
    return performance.now() - began;
  };
  const report = (label: string, times: number[]) => {
    if (!times.length) return;
    times.sort((a, b) => a - b);
    console.log(
      kind,
      label,
      times.length,
      "p50 / p95 ms",
      ...[0.5, 0.95].map((p) => times[Math.ceil(p * times.length) - 1]?.toFixed(2)),
    );
  };
  const times = [];
  for (let n = 0; n < 30; n++) times.push(await sample());
  report("warm", times);
  if (managed && process.argv.includes("--tracks")) {
    const start = performance.now();
    const path = "media/" + id + "/tracks";
    const [one, two] = await Promise.all([request(path), request(path)]);
    if (JSON.stringify(one) !== JSON.stringify(two)) throw Error();
    console.log(kind, "paired track requests ms", (performance.now() - start).toFixed(1));
  }
  if (refresh) {
    let done = false;
    const pending = refresh()
      .then(
        () => true,
        () => false,
      )
      .finally(() => {
        done = true;
      });
    const during = [];
    const began = performance.now();
    while (!done && during.length < 300) {
      during.push(await sample());
      await sleep(100);
    }
    if (!(await pending)) throw Error();
    console.log("Refresh ms", Math.round(performance.now() - began));
    report("during refresh", during);
  }
}

export async function duplicatePicker(request: Request, lists: unknown[], expand: boolean) {
  const available = z
    .array(
      z.object({
        id: z.number(),
        connectionKind: z.string().nullish(),
        enabled: z.boolean(),
        parts: z.number(),
      }),
    )
    .parse(lists);
  for (const list of available.filter(
    (p) => p.enabled && p.connectionKind === "xtream" && p.parts & 4,
  )) {
    const path = "playlists/" + list.id + "/shows";
    const page = shows.parse(await request(path + "?kind=episode&offset=0"));
    const seen = new Set<string>();
    for (const item of page.items) {
      const key = item.provider;
      if (!key || !/^tmdb:\d+$/.test(key) || seen.has(key)) continue;
      seen.add(key);
      const query = { kind: "series", playlist: list.id, title: item.title, providers: [key] };
      const candidates = async () =>
        shows
          .parse(await request("library/matches", query))
          .items.filter((s) => s.provider === key);
      const lookup = performance.now();
      const versions = await candidates();
      console.log("Series lookup ms", (performance.now() - lookup).toFixed(2));
      if (versions.length < 4) continue;
      const missing = versions.filter((s) => s.expanded === false);
      console.log(
        "Duplicate series candidates",
        versions.length,
        "cached",
        versions.filter((s) => s.expanded).length,
      );
      if (!expand) return;
      const episode = {
        ...query,
        kind: "episode",
        providers: [key + ":1:1"],
        season: 1,
        episode: 1,
      };
      const read = async () => matches.parse(await request("library/matches", episode)).items;
      if (missing.length < 3) return;
      const prior = await read();
      const queue = missing.slice(0, 3);
      let first: number | undefined;
      const start = performance.now();
      const worker = async () => {
        for (let show = queue.shift(); show; show = queue.shift()) {
          await request(path + "/" + show.ref + "/episodes", {});
          const found = await read();
          if (found.length > prior.length) first ??= performance.now() - start;
        }
      };
      await Promise.all([worker(), worker()]);
      const after = await candidates();
      console.log(
        "Three expansion checks, newly cached",
        after.filter((s) => s.expanded && missing.some((m) => m.ref === s.ref)).length,
        "first new episode ms",
        first?.toFixed(1) ?? "no match",
      );
      return;
    }
  }
  console.log("No duplicate sample on first pages");
}
