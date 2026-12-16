# Nuvora

Your entertainment. Your universe.

Nuvora is a cross-platform media application in early development. Read the [specification](PROJECT_SPEC.md), [architecture](ARCHITECTURE.md), [roadmap](ROADMAP.md) and [current status](PROGRESS.md). See [contributing](CONTRIBUTING.md) and [security](SECURITY.md) before testing.

## Local development

Use Node.js 24.12 or newer within 24.x and npm. Run `npm ci`, then `npm run check` for Biome, strict type checking, builds and tests. Run `npm run bench` to stream 2.6 million synthetic M3U entries through the parser.

## Standalone desktop

Install mpv on PATH. Use `npm run desktop -- /path/to/movie.mp4` to play a file. Pass an authorized M3U file to list entries, then append a one-based number to play one. Local history and mpv resume files live in `~/.config/nuvora` or `NUVORA_HOME`. This is a command-line client. FFmpeg and mpv enable the headless playback test.

## Nuvora Server

Run `npm run build` then `npm start` from the repository root. The default local service uses `http://127.0.0.1:8787` with a persistent embedded database and media key under `.nuvora/`. Check `/health`. See [API instructions](docs/api.md). Run `npm run dev` for server source reloads.

For the deployment database integration test, set `NUVORA_TEST_DATABASE_URL` to an **empty disposable PostgreSQL database** and run `node tests/server.test.ts` once. The suite creates a schema and test accounts.
