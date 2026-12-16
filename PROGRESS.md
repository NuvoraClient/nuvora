# Progress

## 2026-12-16 · Foundation

Read the permanent specification and inspected the initial repository. Established the session protocol, architecture and acceptance gates.

Linux has Node 24, FFmpeg, mpv, Chrome and Android SDKs. Xcode, Apple hardware, Android virtual devices and KVM are unavailable here.

The standalone CLI and streaming M3U parser passed `npm run check` on Linux with Node 24.22.1. Four tests include headless mpv playback of generated WebM and SQLite persistence. The parser-only benchmark read 2.6 million synthetic entries in 3.752 s at 240,120 KiB peak process RSS. Database ingestion and device playback require separate measurements.

## Connected server

Six server assertions and subtests passed against embedded PostgreSQL and a disposable PostgreSQL 18.7 Linux instance. Coverage includes migrations and reopen, session revocation, administrator permissions, batched import, pagination, encrypted URLs, favorites and stale progress rejection. The API has fixed-lifetime cookies. Refresh rotation, device pairing, recovery and comprehensive settings remain open.

## Browser workflow

Section 31 passed locally with a temporary server, an administrator and two independent viewer profiles in headless Chrome. The test decoded generated HLS and WebM, resumed at eight seconds, changed playlist permissions and checked responsive views at 1280 and 375 pixels. Live classification used a synthetic HLS presentation. Real provider behavior, live-edge recovery and production load remain unverified.

## Platform and deployment checks

Built the Linux x86_64 image using Podman. Docker Compose with the Podman API and PostgreSQL 18.7 passed health, web serving, administrator setup and restart persistence. The OCI build ignored Docker HEALTHCHECK, so the check used HTTP directly. ARM64 and restore procedures are unverified.

The pinned Android wrapper built the debug APK and ran lint with zero errors and four version advisories (target SDK, Gradle, plugin and AndroidX Core). Device playback and TV navigation are untested. The Apple project YAML parses, but Swift compilation and playback need macOS. Remote CI has not run. See [platforms](docs/platforms.md).

Next finish the provider boundaries and strengthen the server account workflow. Keep native testing on the roadmap.
