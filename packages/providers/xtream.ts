import type { Source } from "../../core/media.ts";
import { bounded, type Provider, upstream } from "./transport.ts";

type Fields = Record<string, unknown>;
function text(value: unknown, limit = 250) {
  return typeof value === "string" || typeof value === "number"
    ? String(value)
        .replace(/\p{Cc}/gu, " ")
        .trim()
        .slice(0, limit)
    : "";
}
function id(value: unknown) {
  const v = text(value);
  return /^\d{1,15}$/.test(v) ? v : "";
}
function records(value: unknown): Fields[] {
  if (!Array.isArray(value) || value.length > 500000) throw Error("Invalid Xtream catalog");
  return value.filter((v) => v && typeof v === "object" && !Array.isArray(v));
}
function client({ endpoint: { url, username, password }, ...scope }: Provider) {
  if (!username || !password) throw Error("Missing credentials");
  const provider = { ...scope, endpoint: { url, username, password } };
  return {
    async query(action: string, ref?: string) {
      const target = new URL("/player_api.php", url);
      target.search = new URLSearchParams({
        username,
        password,
        ...(action ? { action } : {}),
        ...(ref ? { series_id: ref } : {}),
      }).toString();
      const res = await upstream(provider, target.href, undefined, AbortSignal.timeout(90000));
      return JSON.parse((await bounded(res, 64 * 1024 * 1024)).toString());
    },
    stream(section: string, key: string, ext: unknown) {
      const type = text(ext);
      return new URL(
        "/" +
          section +
          "/" +
          encodeURIComponent(username) +
          "/" +
          encodeURIComponent(password) +
          "/" +
          key +
          "." +
          (/^[a-zA-Z0-9]{2,6}$/.test(type) ? type : "mp4"),
        url,
      ).href;
    },
  };
}
export async function* xtreamCatalog(provider: Provider, parts: number): AsyncGenerator<Source> {
  const api = client(provider);
  const profile = await api.query("");
  if (!profile?.user_info || String(profile.user_info.auth) !== "1")
    throw Error("Xtream API unavailable");
  const available = profile.user_info.allowed_output_formats;
  const formats = ["m3u8", "ts", "mpd"].filter(
    (f) => Array.isArray(available) && available.includes(f),
  );
  for (const section of ["live", "vod", "series"]) {
    const live = section === "live",
      series = section === "series";
    if (!(parts & (live ? 9 : series ? 4 : 2))) continue;
    const groups = new Map<string, { name: string; order: number }>();
    for (const row of records(await api.query("get_" + section + "_categories"))) {
      const code = id(row.category_id);
      if (code) groups.set(code, { name: text(row.category_name), order: groups.size });
    }
    for (const row of records(
      await api.query(series ? "get_series" : "get_" + section + "_streams"),
    )) {
      const code = id(row.category_id) || "0",
        group = groups.get(code);
      const name = text(row.name, 470),
        ref = id(series ? row.series_id : row.stream_id);
      if (!name || !ref) continue;
      const radio =
        live && (row.stream_type === "radio" || ["1", "true"].includes(text(row.is_radio)));
      if (live && !(parts & (radio ? 8 : 1))) continue;
      const year = text(row.year || row.releaseDate).slice(0, 4);
      const icon = text(row.cover || row.stream_icon, 2048);
      const item = {
        title:
          !live && /^\d{4}$/.test(year) && !name.includes(year) ? name + " (" + year + ")" : name,
        group: group?.name || "Other",
        categoryId: code,
        groupOrder: group?.order ?? groups.size,
        providerId: text(row.epg_channel_id),
        ...(icon ? { logo: icon } : {}),
      };
      if (series) yield { ...item, url: "nuvora-show:" + ref, kind: "episode", showRef: ref };
      else if (live) {
        const variants = Object.fromEntries(formats.map((f) => [f, api.stream("live", ref, f)]));
        yield {
          ...item,
          kind: radio ? "radio" : "live",
          url: api.stream("live", ref, formats[0] ?? "ts"),
          formats: { dash: formats[0] === "mpd", ...variants },
        };
      } else yield { ...item, kind: "vod", url: api.stream("movie", ref, row.container_extension) };
    }
  }
}
export async function xtreamEpisodes(
  provider: Provider,
  show: { ref: string; title: string; code: string; category: string },
  series: string,
) {
  const api = client(provider);
  const { episodes } = await api.query("get_series_info", show.ref);
  const results: Source[] = [];
  for (const [key, season] of Object.entries(episodes)) {
    if (!/^[1-9]\d{0,4}$/.test(key)) continue;
    for (const row of records(season)) {
      const ref = id(row.id),
        episode = Number(row.episode_num);
      if (!ref || !Number.isInteger(episode) || episode < 1 || episode > 99999) continue;
      const label = "S" + key.padStart(2, "0") + "E" + String(episode).padStart(2, "0");
      const detail = text(row.title);
      const title =
        show.title + " " + label + (detail && !detail.includes(label) ? " " + detail : "");
      results.push({
        title: title.slice(0, 512),
        providerId: "",
        group: show.category,
        categoryId: show.code.slice(2),
        series,
        season: Number(key),
        episode,
        kind: "episode",
        url: api.stream("series", ref, row.container_extension),
      });
      if (results.length > 25000) throw Error("Series too large");
    }
  }
  return results;
}
