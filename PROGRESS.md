# Progress

## 2026-12-16 · Foundation

Read the permanent specification and inspected the initial repository. Established the session protocol, architecture and acceptance gates.

Linux has Node 24, FFmpeg, mpv, Chrome and Android SDKs. Xcode, Apple hardware, Android virtual devices and KVM are unavailable here.

The standalone CLI and streaming M3U parser passed `npm run check` on Linux with Node 24.22.1. Four tests include headless mpv playback of generated WebM and SQLite persistence. The parser-only benchmark read 2.6 million synthetic entries in 3.752 s at 240,120 KiB peak process RSS. Database ingestion and device playback require separate measurements.

## Connected server

Eight server assertions and subtests passed against embedded PostgreSQL and a disposable PostgreSQL 18.7 Linux instance. Coverage includes migrations and reopen, session revocation, administrator permissions, batched import, pagination, encrypted URLs, favorites and stale progress rejection. The API has fixed-lifetime cookies. Refresh rotation, QR pairing, recovery and comprehensive settings remain open.

## Browser workflow

Section 31 passed locally with a temporary server, an administrator and two independent viewer profiles in headless Chrome. The test decoded generated HLS and WebM, resumed at eight seconds, changed playlist permissions and checked responsive views at 1280 and 375 pixels. Live classification used a synthetic HLS presentation. Real provider behavior, live-edge recovery and production load remain unverified.

## Platform and deployment checks

Built the Linux x86_64 image using Podman. Docker Compose with the Podman API and PostgreSQL 18.7 passed health, web serving, administrator setup and restart persistence. The Docker-format image passed its health check. A disposable pg_dump restore preserved the owner account. ARM64 and a full media restore are unverified.

The pinned Android wrapper built the debug APK and ran lint with zero errors and four version advisories (target SDK, Gradle, plugin and AndroidX Core). Device playback and TV navigation are untested. The Apple project YAML parses, but Swift compilation and playback need macOS. Remote CI has not run. See [platforms](docs/platforms.md).

## Nuvora Connect

API checks on both database engines verified pairing expiration, single-use redemption and owner-scoped revocation. Chrome paired the second profile and confirmed it lost access after revocation.

## Provider and performance checks

Verified a populated v1 upgrade and unknown-version rejection, offline manifest and catalog validation, source classification, clean npm install, build, local startup, graceful shutdown, Chrome workflow and both database benchmarks. See [measurements](docs/performance.md).

## Settings and current verification

All 18 tests in `npm run check` passed, with no skips. The eight server tests also passed on PostgreSQL 18.7. `npm run e2e` passed with a managed OLED theme, paired browser, device revocation and media resume. Both database adapters verified lock enforcement and preference restoration after unlock. Vite reports a lazy HLS chunk above 500 kB and client-only directives in Lucide. No browser runtime errors were observed.

## Resume here

1. Close the remaining Phase 1 platform checks in [docs/platforms.md](docs/platforms.md). Run the Apple builds on macOS and exercise media playback on Android and TV hardware. Keep untested combinations explicitly unverified.
2. Connect the native players to Nuvora Connect. Start with `/api/pairing/redeem`, secure platform storage and paginated library access. Verify revocation before exposing managed media offline.
3. Continue Phase 2 with refresh rotation, recovery, account management and settings precedence. Add migration, permission and browser tests with each change. Keep configuration import and export unavailable to regular managed users.
