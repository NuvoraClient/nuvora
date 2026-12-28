import { z } from "zod";
import type { Provider, ProviderJson } from "./transport.ts";

type Details = {
  id?: number;
  poster_path?: string | null;
  backdrop_path?: string | null;
  title?: string;
  overview?: string | null;
  poster?: string;
  background?: string;
  logo?: string;
  rating?: string;
  year?: number;
};
type Matches = { movie?: Details; series?: Details };
const json = z.record(z.string(), z.unknown());
const tmdbImage = z
  .string()
  .regex(/^\/[a-zA-Z0-9_-]+\.jpg$/)
  .nullish();
const tmdbItem = z.object({
  id: z.int().positive(),
  overview: z.string().max(6000).nullish(),
  poster_path: tmdbImage,
  backdrop_path: tmdbImage,
});
function text(value: unknown, limit = 300) {
  return typeof value === "string" && value.trim() && value !== "N/A"
    ? value.trim().slice(0, limit)
    : undefined;
}
function art(value: unknown, host: string) {
  const url = typeof value === "string" && value.length <= 2048 ? URL.parse(value) : null;
  if (
    url?.origin === "https://" + host &&
    !url.username &&
    !url.password &&
    !url.hash &&
    !url.search
  )
    return url.href;
}
function rating(raw: unknown) {
  const value = Number(raw);
  if (raw != null && value > 0 && value <= 10) return value.toFixed(1);
}
function year(raw: unknown) {
  const value = Number(String(raw).slice(0, 4));
  if (Number.isInteger(value) && value >= 1880 && value <= 2100) return value;
}

async function tvdbLogin(service: Provider, request: ProviderJson, signal: AbortSignal) {
  const result = await request(service, "/v4/login", {
    signal,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ apikey: service.endpoint.key, pin: service.endpoint.pin }),
  });
  return z.object({ data: z.object({ token: z.string().min(1).max(8192) }) }).parse(result).data
    .token;
}
export async function lookupMetadata(
  service: Provider,
  request: ProviderJson,
  imdb: string,
  type: "movie" | "series" | undefined,
  signal: AbortSignal,
): Promise<Matches> {
  if (!/^tt[0-9]{7,10}$/.test(imdb)) throw Error("Invalid title");
  const { kind, endpoint } = service;
  if (kind === "metadata") {
    const result = z
      .object({ movie_results: z.array(tmdbItem), tv_results: z.array(tmdbItem) })
      .parse(await request(service, "/3/find/" + imdb + "?external_source=imdb_id", { signal }));
    const matches: Matches = { movie: result.movie_results[0], series: result.tv_results[0] };
    const item = type && matches[type];
    if (item && !signal.aborted) {
      // Artwork is optional. Use the ID from this lookup and never let a slow
      // images response discard a successful match or supply arbitrary URLs.
      const path = type === "movie" ? "movie" : "tv";
      try {
        const images = json.parse(
          await request(service, `/3/${path}/${item.id}/images?include_image_language=en,null`, {
            signal: AbortSignal.any([signal, AbortSignal.timeout(1500)]),
          }),
        );
        if (images.id === item.id && Array.isArray(images.logos)) {
          const logos = images.logos.filter(
            (row) =>
              typeof row?.file_path === "string" && /^\/[a-zA-Z0-9_-]+\.png$/.test(row.file_path),
          );
          const logo =
            logos.find((row) => row.iso_639_1 === "en") ??
            logos.find((row) => row.iso_639_1 === null);
          if (logo) item.logo = "https://image.tmdb.org/t/p/w500" + logo.file_path;
        }
      } catch {
        // Keep the existing poster, backdrop and text title.
      }
    }
    return matches;
  }
  if (kind === "tvdb") {
    const token = await tvdbLogin(service, request, signal);
    const result = z.object({ data: z.array(json) }).parse(
      await request(service, "/v4/search/remoteid/" + imdb, {
        signal,
        headers: { Authorization: "Bearer " + token },
      }),
    );
    const details: Matches = {};
    for (const category of ["movie", "series"] as const) {
      const matches = result.data.map((entry) => entry[category]).filter(Boolean);
      if (matches.length !== 1) continue;
      const row = json.parse(matches[0]);
      details[category] = {
        title: text(row.name),
        overview: text(row.overview, 6000),
        year: year(row.year ?? row.firstAired),
        poster: art(row.image, "artworks.thetvdb.com"),
      };
    }
    return details;
  }
  if (kind === "imdb") {
    const query =
      'query { title(id: "' +
      imdb +
      '") { id titleType { id } titleText { text } releaseYear { year } ratingsSummary { aggregateRating } } }';
    const result = await request(service, "/graphql", {
      signal,
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ query }),
    });
    const {
      data: { title: row },
    } = z
      .object({
        data: z.object({
          title: z.object({
            id: z.literal(imdb),
            titleType: z.object({ id: z.string() }),
            titleText: json,
            releaseYear: json.nullish(),
            ratingsSummary: json.nullish(),
          }),
        }),
      })
      .parse(result);
    const category = ["tvSeries", "tvMiniSeries"].includes(row.titleType.id)
      ? "series"
      : ["movie", "tvMovie", "short", "video"].includes(row.titleType.id)
        ? "movie"
        : null;
    return category
      ? {
          [category]: {
            title: text(row.titleText.text),
            year: year(row.releaseYear?.year),
            rating: rating(row.ratingsSummary?.aggregateRating),
          },
        }
      : {};
  }
  if (kind === "omdb") {
    const row = json.parse(
      await request(
        service,
        "/?" + new URLSearchParams({ i: imdb, plot: "full", apikey: endpoint.key ?? "" }),
        { signal },
      ),
    );
    if (
      row.Response !== "True" ||
      row.imdbID !== imdb ||
      (row.Type !== "series" && row.Type !== "movie")
    )
      throw Error("OMDb unavailable");
    return {
      [row.Type]: {
        title: text(row.Title),
        year: year(row.Year),
        overview: text(row.Plot, 6000),
        rating: rating(row.imdbRating),
        poster: art(row.Poster, "m.media-amazon.com"),
      },
    };
  }
  if (kind === "fanart" && type) {
    const movie = type === "movie";
    const row = json.parse(
      await request(service, "/v3.2/" + (movie ? "movies" : "tv") + "/" + imdb + "?source=imdb", {
        signal,
      }),
    );
    function image(field: string) {
      const list = row[field];
      if (Array.isArray(list))
        for (const item of list) {
          const value = item?.url;
          const url = art(
            typeof value === "string"
              ? value.replace(/^http:\/\/assets\.fanart\.tv\//, "https://assets.fanart.tv/")
              : value,
            "assets.fanart.tv",
          );
          if (url) return url;
        }
    }
    const poster = image(movie ? "movieposter" : "tvposter"),
      background = image(movie ? "moviebackground" : "showbackground");
    const logo =
      image(movie ? "hdmovielogo" : "hdtvlogo") ?? image(movie ? "movielogo" : "clearlogo");
    return poster || background || logo ? { [type]: { poster, background, logo } } : {};
  }
  return {};
}

export async function testMetadata(service: Provider, request: ProviderJson, signal: AbortSignal) {
  if (service.kind === "tvdb") return tvdbLogin(service, request, signal);
  if (service.kind === "metadata") return request(service, "/3/configuration", { signal });
  const result = await lookupMetadata(service, request, "tt0137523", "movie", signal);
  if (!result.movie) throw Error("Metadata unavailable");
}

// Merge independently. A failed provider cannot prevent the others from returning details.
export async function enrich(
  services: Provider[],
  request: ProviderJson,
  imdb: string,
  type?: "movie" | "series",
) {
  const signal = AbortSignal.timeout(6000);
  const responses = await Promise.allSettled(
    services.map((service) => lookupMetadata(service, request, imdb, type, signal)),
  );
  const result: Matches = {};
  for (const [index, response] of responses.entries()) {
    if (response.status === "rejected") continue;
    for (const category of ["movie", "series"] as const) {
      const item = response.value[category];
      if (!item || (type && type !== category)) continue;
      result[category] ??= {};
      const details = result[category];
      for (const [key, value] of Object.entries(item)) {
        if (
          value != null &&
          value !== "" &&
          (services[index]?.kind === "fanart" || !Object.hasOwn(details, key))
        )
          Object.assign(details, { [key]: value });
      }
    }
  }
  return result;
}
