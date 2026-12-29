# Third-party notices

Nuvora source is distributed under the MIT license in LICENSE. The following components retain their own licenses.

- Android and the web interface bundle [Manrope](https://github.com/google/fonts/tree/main/ofl/manrope) by the Manrope Project Authors under the [SIL Open Font License 1.1](../apps/android/app/src/main/assets/licenses/Manrope-OFL.txt).
- Android includes AndroidX, Media3, Kotlin, coroutines, OkHttp, Okio, ZXing and SMBJ with its dependencies. Read **Settings → System → About Nuvora → Licenses** or the text files in the APK under `assets/licenses/`.
- Dashboard and web dependencies include React, Lucide and QRCode.react. The build gathers their notices from the locked npm packages. Node.js builds web assets, runs tests and supports migration from embedded PGlite.
- Nuvora Server uses Rust with Axum, Tokio, SQLx, smb-rs and the other packages in `Cargo.lock`. The Alpine image links distribution OpenSSL and musl. PostgreSQL runs in a separate official container. Each release includes architecture-specific SPDX image inventories, CycloneDX Cargo inventories and combined notices in `notices-amd64.txt` and `notices-arm64.txt`. Inside the image see `/srv/dist/web/THIRD_PARTY.txt` and `/srv/rust-sbom.cdx.json`.
- The packaged copies of [binrw](https://github.com/jam1garner/binrw/blob/db9ef7bece9525057001edd260439fa2748287df/LICENSE), [smb-rs](https://github.com/afiffon/smb-rs/blob/7fc4051e2b1c63195b496f057840bb4b2e70173e/LICENSE.md) and [simd](https://github.com/Nugine/simd/blob/d74c030d9dc4f3cae02146d1f497ff62726ef09a/LICENSE) correspond to the locked crates. See `infrastructure/licenses` and `infrastructure/rust-notices.mjs`.

- External catalog, artwork, guide, addon and media services have their own terms. Their content is outside the Nuvora source license.

For source builds see `package-lock.json`, `apps/android/app/build.gradle.kts`, `Cargo.lock` and `infrastructure/Dockerfile`. FFmpeg and mpv are used for development checks.
