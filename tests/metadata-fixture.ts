import assert from "node:assert/strict";
import type { IncomingMessage, ServerResponse } from "node:http";

export function metadataFixture(req: IncomingMessage, res: ServerResponse) {
  const path = req.url ?? "";
  if (!path.startsWith("/metadata/") && path !== "/graphql") return false;
  assert.ok(!req.headers.cookie && !req.headers["x-nuvora"]);
  const json = (value: object) =>
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(value));
  switch (path) {
    case "/metadata/3/trending/movie/week?language=en-US":
    case "/metadata/3/trending/tv/week?language=en-US":
    case "/metadata/3/movie/popular?language=en-US":
    case "/metadata/3/tv/popular?language=en-US":
      assert.equal(req.headers.authorization, "Bearer movie-test");
      json({ results: [{ id: 77, title: "Winter", name: "Snowfall" }] });
      break;
    case "/metadata/3/tv/77?append_to_response=credits,videos&language=en-US":
    case "/metadata/3/tv/77/season/1?append_to_response=credits,videos&language=en-US":
    case "/metadata/3/tv/77/season/1/episode/3?append_to_response=credits,videos&language=en-US":
      assert.equal(req.headers.authorization, "Bearer movie-test");
      json({
        id: 77,
        name: "Snowfall",
        season_number: 1,
        episode_number: 3,
        credits: { cast: [{ name: "Amy" }], crew: [{ name: "Leo", job: "Director" }] },
        videos: { results: [{ site: "YouTube", type: "Trailer", key: "abcd-123_45" }] },
      });
      break;
    case "/metadata/3/movie/77?append_to_response=credits,videos&language=en-US":
      assert.equal(req.headers.authorization, "Bearer movie-test");
      json({ id: 77, title: "Winter", overview: "First snow.", poster_path: "/snow.jpg" });
      break;
    case "/metadata/3/movie/78?append_to_response=credits,videos&language=en-US":
      res.writeHead(302, { location: "/metadata/unexpected" }).end();
      break;
    case "/metadata/v4/login":
      assert.equal(req.headers.authorization, undefined);
      assert.equal(req.method, "POST");
      json({ data: { token: "series-test" } });
      break;
    case "/metadata/v4/episodes/42/extended":
      assert.equal(req.headers.authorization, "Bearer series-test");
      json({
        data: { id: 42, name: "Spring", seriesId: 55, image: "https://unsafe.invalid/a.jpg" },
      });
      break;
    case "/metadata/v3.2/tv/55":
    case "/metadata/v3.2/movies/77":
      assert.equal(req.headers.authorization, undefined);
      assert.equal(req.headers["api-key"], "fan-test");
      json({ tvposter: [{ url: "https://assets.fanart.tv/spring.jpg" }] });
      break;
    case "/graphql":
      assert.equal(req.headers.authorization, "Bearer imdb-test");
      assert.equal(req.method, "POST");
      json({
        data: {
          title: {
            id: "tt1234567",
            titleType: { id: "movie" },
            titleText: { text: "Sunlight" },
            releaseYear: { year: 2009 },
          },
        },
      });
      break;
    default:
      assert.fail("Unexpected metadata request");
  }
  return true;
}
