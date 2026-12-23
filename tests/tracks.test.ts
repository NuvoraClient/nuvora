import assert from "node:assert/strict";
import test from "node:test";
import { providerTracks, trackInfo } from "../packages/providers/tracks.ts";

const url = "https://provider.invalid";
const endpoint = { url, username: "viewer", password: "private" };
test("Xtream reads only the selected movie's metadata and strips unrelated provider fields", async () => {
  const result = await providerTracks(
    { endpoint, kind: "xtream", lan: false },
    async (_, path) => {
      const target = new URL(path, url);
      assert.equal(target.searchParams.get("action"), "get_vod_info");
      assert.equal(target.searchParams.get("vod_id"), "72");
      return {
        info: {
          video: { codec_name: "hevc", height: 1080 },
          audio: {
            codec_name: "dts",
            profile: "DTS-HD MA",
            channels: 8,
            tags: { language: "eng" },
          },
          url,
        },
      };
    },
    url + "/movie/viewer/private/72.mp4",
    "",
  );
  assert.equal(
    JSON.stringify(result),
    '{"video":{"codec":"hevc","height":1080},"audio":[{"codec":"dts","channels":8,"language":"eng","profile":"dts-hd ma"}]}',
  );
  assert.equal(
    JSON.stringify(
      trackInfo({ Codec: url, Height: -1 }, [
        { Codec: "token", Language: url, Profile: "private" },
      ]),
    ),
    '{"video":{},"audio":[{}]}',
  );
});
test("Xtream uses the requested episode and accepts track arrays", async () => {
  const result = await providerTracks(
    { endpoint, kind: "xtream", lan: false },
    async (_, path) => {
      assert.equal(new URL(path, url).searchParams.get("series_id"), "27");
      return {
        episodes: [
          [
            { id: 76, info: { video: { codec_name: "h264" } } },
            {
              id: 77,
              info: {
                video: [{ codec_name: "hevc", avg_frame_rate: "24000/1001" }],
                audio: [{ codec_name: "aac" }, { codec_name: "ac3", channels: 6 }],
              },
            },
          ],
        ],
      };
    },
    url + "/series/viewer/private/77.mkv",
    "",
    "27",
  );
  assert.equal(result?.video.codec, "hevc");
  assert.equal(result?.video.fps, 23.976);
  assert.equal(result?.audio[1]?.channels, 6);
});
test("Plex technical details come from the matching playable part", async () => {
  const part = "/library/parts/82/movie.mkv";
  const result = await providerTracks(
    { endpoint, kind: "plex", lan: false },
    async (_, path) => {
      assert.equal(path, "/library/metadata/11");
      return {
        MediaContainer: {
          Metadata: [
            {
              ratingKey: "11",
              Media: [
                { videoCodec: "av1", Part: [{ key: "/another" }] },
                {
                  videoCodec: "h264",
                  height: 720,
                  Part: [{ key: part, Stream: [{ streamType: 2, codec: "aac", channels: 2 }] }],
                },
              ],
            },
          ],
        },
      };
    },
    url + part,
    "11",
  );
  assert.equal(result?.video.codec, "h264");
  assert.equal(result?.audio[0]?.channels, 2);
});

test("Xtream matches flat episode lists and decodes nested ffprobe streams without exposing paths", async () => {
  const result = await providerTracks(
    { endpoint, kind: "xtream", lan: false },
    async () => ({
      episodes: [
        { id: 76, video: { codec_name: "av1" } },
        {
          id: "77",
          info: JSON.stringify({
            streams: [
              { codec_type: "video", codec_name: "hevc", height: "2160", path: "private" },
              { codec_type: "audio", codec_name: "ac3", channels: "6" },
            ],
          }),
        },
      ],
    }),
    url + "/series/viewer/private/77.mkv",
    "",
    "27",
  );
  assert.deepEqual(JSON.parse(JSON.stringify(result)), {
    video: { codec: "hevc", height: 2160 },
    audio: [{ codec: "ac3", channels: 6 }],
  });
});

test("Xtream accepts JSON-encoded audio and video arrays", async () => {
  const result = await providerTracks(
    { endpoint, kind: "xtream", lan: false },
    async () => ({
      info: {
        video: '[{"codec_name":"hevc","fps":24}]',
        audio: '[{"codec_name":"aac","channels":2}]',
      },
    }),
    url + "/movie/viewer/private/88.mp4",
    "",
  );
  assert.equal(result?.video.fps, 24);
  assert.equal(result?.audio[0]?.codec, "aac");
});
