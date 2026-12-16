# Progress

## 2026-12-16 · Foundation

Read the permanent specification and inspected the initial repository. Established the session protocol, architecture and acceptance gates.

Linux has Node 24, FFmpeg, mpv, Chrome and Android SDKs. Docker, Xcode and Apple hardware are unavailable here.

The standalone CLI and streaming M3U parser passed `npm run check` on Linux with Node 24.22.1. Four tests include headless mpv playback of generated WebM and SQLite persistence. The parser-only benchmark read 2.6 million synthetic entries in 3.752 s at 240,120 KiB peak process RSS. Database ingestion and device playback require separate measurements.

## Connected server

Six server assertions and subtests passed against embedded PostgreSQL and a disposable PostgreSQL 18.7 Linux instance. Coverage includes migrations and reopen, session revocation, administrator permissions, batched import, pagination, encrypted URLs, favorites and stale progress rejection. The API has fixed-lifetime cookies. Refresh rotation, device pairing, recovery and comprehensive settings remain open.

## Browser workflow

Section 31 passed locally with a temporary server, an administrator and two independent viewer profiles in headless Chrome. The test decoded generated HLS and WebM, resumed at eight seconds, changed playlist permissions and checked responsive views at 1280 and 375 pixels. Live classification used a synthetic HLS presentation. Real provider behavior, live-edge recovery and production load remain unverified. Next build native adapters and deployment files.
