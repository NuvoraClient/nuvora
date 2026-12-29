# Contributing to Nuvora

Follow the startup checklist in [AGENTS.md](AGENTS.md). Use one focused branch per change. Keep API schemas, database migrations, automated tests and user instructions together. Never edit an applied migration. Add a new version and verify both a clean install and an upgrade.

Server changes use the pinned Rust workspace and [PostgreSQL test fixtures](docs/rust-migration.md). Keep server rules in `core/rust`, reusable adapters in `packages/*/rust` and the process and HTTP layer in `server/src`. Before committing, run `npm run format` and `npm run check`. Use `npm run test:parity` for changes affecting the beta 4 contract or existing data.

Review the staged diff and run the relevant client checks in the README. Use Conventional Commits. Describe the affected platforms, validation, remaining limitations and relevant issues in the pull request. Attach UI screenshots with private data removed.
