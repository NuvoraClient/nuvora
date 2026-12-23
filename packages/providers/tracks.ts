import type { Provider, ProviderJson } from "./transport.ts";

type Fields = Record<string, unknown>;
function fields(value: unknown): Fields {
  return value && typeof value === "object" && !Array.isArray(value) ? (value as Fields) : {};
}
function rows(value: unknown) {
  return Array.isArray(value) ? value.slice(0, 512).map(fields) : [];
}
function number(value: unknown, max: number) {
  const n = typeof value === "string" || typeof value === "number" ? Number(value) : 0;
  return Number.isInteger(n) && n > 0 && n <= max ? n : undefined;
}
function token(value: unknown, pattern: RegExp) {
  return typeof value === "string" && pattern.test(value) ? value.toLowerCase() : undefined;
}
const videoCodec = /^(?:h\.?26[45]|avc1?|hevc|vp[89]|av0?1|mpeg[124]video|mpeg4|vc1|dvhe|dvh1)$/i;
const audioCodec =
  /^(?:aac|mp[23]|e?ac-?3(?:-joc)?|truehd|mlp|dts(?:-?hd(?:-?ma)?)?|dca|flac|opus|vorbis|alac|pcm(?:_[a-z0-9]{2,8})?)$/i;
const range =
  /^(?:sdr|hlg|hdr|hdr10(?:\+|plus)?|dolby ?vision|dovi(?:withhdr10(?:plus)?|withsdr|withhlg)?|dv)$/i;
const profile = /^(?:dts[- ]hd (?:ma|hra|master audio)|atmos|e-ac-3 joc|truehd atmos)$/i;

// Only bounded technical values leave the server. Provider responses can
// include local file paths, access tokens, subtitles and playback URLs.
export function trackInfo(video: Fields, audio: Fields[]) {
  const ratio = String(
    video.RealFrameRate ??
      video.AverageFrameRate ??
      video.avg_frame_rate ??
      video.r_frame_rate ??
      video.frameRate ??
      video.fps ??
      "",
  ).split("/");
  const fps = Number(ratio[0]) / Number(ratio[1] ?? 1);
  return {
    video: {
      codec: token(video.Codec ?? video.codec_name ?? video.codec, videoCodec),
      width: number(video.Width ?? video.width, 16384),
      height: number(video.Height ?? video.height, 16384),
      range:
        token(video.VideoRangeType ?? video.VideoRange ?? video.range, range) ??
        (video.color_transfer === "smpte2084"
          ? "hdr"
          : video.color_transfer === "arib-std-b67"
            ? "hlg"
            : undefined),
      fps: fps > 0 && fps <= 240 ? Math.round(fps * 1000) / 1000 : undefined,
    },
    audio: audio.slice(0, 16).map((a) => ({
      codec: token(a.Codec ?? a.codec_name ?? a.codec, audioCodec),
      channels: number(a.Channels ?? a.channels, 32),
      language: token(a.Language ?? a.languageCode ?? fields(a.tags).language, /^[a-z]{2,3}$/i),
      profile: token(a.Profile ?? a.profile, profile),
    })),
  };
}

// Some Xtream panels wrap the ffprobe result or individual track lists
// in JSON strings. Decode at most once per field and still apply trackInfo.
function unpack(value: unknown): unknown {
  if (typeof value !== "string" || value.length > 131072) return value;
  try {
    return JSON.parse(value);
  } catch {
    return undefined;
  }
}

function xtreamTracks(entry: Fields) {
  const info = fields(unpack(entry.info));
  const read = (key: string) => unpack(info[key]) ?? unpack(entry[key]);
  const streams = rows(read("streams"));
  const v = read("video"),
    a = read("audio");
  const video = Array.isArray(v) ? rows(v)[0] : fields(v);
  const audio = Array.isArray(a)
    ? rows(a)
    : a
      ? [fields(a)]
      : streams.filter((t) => t.codec_type === "audio");
  return trackInfo(
    {
      codec: info.videoCodec ?? info.video_codec ?? entry.videoCodec,
      width: info.width,
      height: info.height,
      ...streams.find((t) => t.codec_type === "video"),
      ...video,
    },
    audio.length
      ? audio
      : [
          {
            codec: info.audioCodec ?? info.audio_codec ?? entry.audioCodec,
            channels: info.audioChannels,
          },
        ],
  );
}

export async function providerTracks(
  provider: Provider,
  request: ProviderJson,
  address: string,
  providerId: string,
  show?: string,
) {
  const { kind, endpoint } = provider;
  const url = new URL(address);
  if (url.origin !== new URL(endpoint.url).origin) return;
  const signal = AbortSignal.timeout(4500);
  const get = async (path: string) => fields(await request(provider, path, { signal }));
  if (kind === "jellyfin" || kind === "emby") {
    const id = /^\/(?:emby\/)?Videos\/([a-zA-Z0-9_-]+)\/stream$/.exec(url.pathname)?.[1];
    if (!id || !endpoint.username) return;
    const user = encodeURIComponent(endpoint.username);
    const path = kind === "emby" ? "/emby/Users/" + user + "/Items" : "/Items";
    const result = await get(
      path +
        "?UserId=" +
        user +
        "&Ids=" +
        id +
        "&Fields=MediaSources,MediaStreams&EnableImages=false&Limit=1",
    );
    const item = rows(result.Items).find((row) => row.Id === id);
    if (!item || item.PlayAccess === "None" || item.PlayAccess === "Restricted") return;
    const sources = rows(item.MediaSources);
    const source = sources.find((s) => s.Id === id) ?? sources[0];
    const streams = rows(source?.MediaStreams).length
      ? rows(source?.MediaStreams)
      : rows(item.MediaStreams);
    return trackInfo(
      {
        Width: source?.Width,
        Height: source?.Height,
        Codec: source?.VideoCodec,
        ...streams.find((t) => t.Type === "Video" && !t.IsExternal && !t.IsImage),
      },
      streams.filter((t) => t.Type === "Audio"),
    );
  }
  if (kind === "plex" && /^\d{1,18}$/.test(providerId)) {
    const result = await get("/library/metadata/" + providerId);
    for (const entry of rows(fields(result.MediaContainer).Metadata)) {
      if (String(entry.ratingKey) !== providerId) continue;
      for (const media of rows(entry.Media)) {
        const part = rows(media.Part).find(
          (p) => typeof p.key === "string" && p.key.split("?")[0] === url.pathname,
        );
        if (!part) continue;
        const tracks = rows(part.Stream);
        const audio = tracks.filter((t) => t.streamType === 2);
        return trackInfo(
          {
            codec: media.videoCodec,
            width: media.width,
            height: media.height,
            ...tracks.find((t) => t.streamType === 1),
          },
          audio.length ? audio : [{ codec: media.audioCodec, channels: media.audioChannels }],
        );
      }
    }
  }
  if (kind === "xtream" && endpoint.username && endpoint.password) {
    const match = /^\/(movie|series)\/[^/]+\/[^/]+\/(\d{1,15})\.[a-z0-9]{2,6}$/i.exec(url.pathname);
    if (!match?.[2]) return;
    const movie = match[1] === "movie";
    if (!movie && !show) return;
    const params = new URLSearchParams({
      username: endpoint.username,
      password: endpoint.password,
      action: movie ? "get_vod_info" : "get_series_info",
      [movie ? "vod_id" : "series_id"]: movie ? match[2] : String(show),
    });
    const result = await get("/player_api.php?" + params);
    if (movie) return xtreamTracks(result);
    const seasons = Array.isArray(result.episodes)
      ? result.episodes
      : Object.values(fields(result.episodes));
    for (const season of seasons) {
      const episodes = Array.isArray(season) ? season : [season];
      const episode = episodes.find((value) => String(fields(value).id) === match[2]);
      if (episode) return xtreamTracks(fields(episode));
    }
  }
}
