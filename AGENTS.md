# Repository Guidelines

## Required Start of Every Codex Session

Before planning or editing, read **all four files in full**, in this order:

1. `PROJECT_SPEC.md` is the permanent specification. Preserve it unless the user explicitly requests a change.
2. `ARCHITECTURE.md` records technical decisions and boundaries.
3. `ROADMAP.md` defines milestones and acceptance criteria.
4. `PROGRESS.md` records verified work, blockers, and the next step.

Inspect `git status --short`, recent commits, and the relevant implementation. Review the README and applicable documentation. Resume the latest unfinished milestone unless the user directs otherwise. If a required document is missing, check Git history and report the gap. Never silently replace the specification.

When the user refers to a numbered goal, look it up in [docs/goals.md](docs/goals.md) after the startup checks. Goal numbers are separate from roadmap phases. For implementation requests, follow the shared instructions and resume the selected goal using `PROGRESS.md`.

## Current Priority

Build the complete Android client first, including phones, tablets and TV. Continue Nuvora Server, the Dashboard and shared infrastructure. Defer feature development for the browser player, desktop and Apple clients until the user changes priorities.

## Project Structure

Keep business rules in `core/`, reusable integrations in `packages/`, and platform adapters in `apps/`. Put Nuvora Server in `server/`, deployment files in `infrastructure/`, cross-component tests in `tests/`, and operating guides in `docs/`. Keep standalone and managed data separate. Enforce permissions on the server.

## Development & Style

Use Node.js 24 and npm from the repository root. Run `npm ci` for locked dependencies and `npm run check` for the quality gates. Consult `README.md` for runtime configuration. Use strict TypeScript, two spaces, camelCase functions, PascalCase components and kebab-case modules. Run `npm run format` before committing. Use centralized design tokens and the product names in the specification.

## Testing & Milestones

Choose the [Android test device](docs/platforms.md#choosing-an-android-test-device) by what changed. Use Android Studio for phone and tablet layouts, quick TV checks and repeatable multi-client tests. Use the NVIDIA SHIELD for real TV playback, provider integration, D-pad navigation with a physical remote, performance, long sessions and hardware output. For a live watch party, pair the SHIELD with a phone emulator and test both host roles.

Always use the [existing accounts on the persistent Rust server](docs/local-library.md#accounts-and-private-data) for signed-in device and provider checks, including emulators. Use a different existing profile per watch party viewer. Report missing access or server support instead of creating replacement accounts or changing grants. Keep automated fixtures isolated with their own synthetic credentials. Report catalog access, actual provider playback and off-network access separately.

On the configured test workstation, use [`npm run server`](docs/local-library.md) on port 18787 and `npm test` for routine real-library checks. The SHIELD connects directly to the PC over LAN. Never tunnel this server through ADB or change the operator’s firewall. Use ADB only for APK deployment and Android client testing. Preserve the running server, private home, Docker volume and SHIELD app data. Never seed, wipe or replace this library with fixtures. Keep connection details out of output, screenshots, documents and Git. Report only aggregate counts, timings and status. Reserve disposable runners and `npm run check` for isolated regression work.

Name tests `*.test.ts` and describe observable behavior. Exercise failure paths, permissions and persistence with synthetic data or authorized media. Never commit secrets, local databases or personal playlists. Run builds and tests after significant changes. Record untested hardware, credentials and platform dependencies explicitly.

Apply section 29 of the specification before claiming completion. Update `PROGRESS.md`, `ROADMAP.md`, the changelog and affected guides with each milestone. Commit verified changes in focused Conventional Commits such as `feat(iptv): stream playlist imports`. Review staged changes and leave unrelated work untouched. Include scope, linked issues, verification and relevant screenshots in pull requests.
