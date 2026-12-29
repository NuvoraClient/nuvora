# Third-party notices

Nuvora source is distributed under the MIT license in LICENSE. The following components retain their own licenses.

- Android and the web interface bundle [Manrope](https://github.com/google/fonts/tree/main/ofl/manrope) by the Manrope Project Authors under the [SIL Open Font License 1.1](../apps/android/app/src/main/assets/licenses/Manrope-OFL.txt).
- Android includes AndroidX, Media3, Kotlin, coroutines, OkHttp, Okio, ZXing and SMBJ with its dependencies. Read **Settings → System → About Nuvora → Licenses** or the text files in the APK under `assets/licenses/`.
- Dashboard and server dependencies include React, Lucide, HLS.js, QRCode.react, Fastify, PGlite and node-postgres. Each build collects installed production dependency notices in `dist/web/THIRD_PARTY.txt`. Release assets include these as `notices-amd64.txt` and `notices-arm64.txt`.
- Nuvora Server includes the Java SMB reader. Its notices are in `/app/licenses/Media-folders.txt` and the adjacent Apache license. The server runtime uses Alpine Linux, Node.js 24 and OpenJDK 17. See the architecture-specific SPDX inventories, the Node distribution license at `/usr/local/LICENSE` and the Java notices under `/usr/lib/jvm/java-17-openjdk/legal/`. PostgreSQL runs as a separate official container.
- Alpine’s Node.js runtime links to SQLite. The server image includes a [SQLite 3.55 maintenance snapshot](https://github.com/sqlite/sqlite/commit/aed5a1e0714c5042478f2a52674362bc219bb75f) built without FTS5 and listed as `sqlite-libs` in the SPDX inventory. See the [SQLite public domain dedication](https://sqlite.org/copyright.html).
- The optional Rust image links the Alpine distributions of OpenSSL and musl. Its THIRD_PARTY.txt also includes Cargo notices and the upstream licenses omitted from some crate archives. The packaged copies of [binrw](https://github.com/jam1garner/binrw/blob/db9ef7bece9525057001edd260439fa2748287df/LICENSE), [smb-rs](https://github.com/afiffon/smb-rs/blob/7fc4051e2b1c63195b496f057840bb4b2e70173e/LICENSE.md) and [simd](https://github.com/Nugine/simd/blob/d74c030d9dc4f3cae02146d1f497ff62726ef09a/LICENSE) correspond to the locked crates. See `infrastructure/licenses` and `infrastructure/rust-notices.mjs`.

- External catalog, artwork, guide, addon and media services have their own terms. Their content is outside the Nuvora source license.

For source builds see `package-lock.json`, `apps/android/app/build.gradle.kts`, `packages/providers/smb/pom.xml` and `infrastructure/Dockerfile`. FFmpeg and mpv are used for development checks.
