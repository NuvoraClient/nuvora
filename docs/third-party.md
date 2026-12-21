# Third-party notices

Nuvora source is distributed under the MIT license in LICENSE. The following components retain their own licenses.

- Android includes AndroidX, Media3, Kotlin, coroutines, OkHttp, Okio, ZXing and SMBJ with its dependencies. Read **Settings → System → About Nuvora → Licenses** or the text files in the APK under `assets/licenses/`.
- Dashboard and server dependencies include React, Lucide, HLS.js, QRCode.react, Fastify, PGlite and node-postgres. Each build collects installed production dependency notices in `dist/web/THIRD_PARTY.txt`. Release assets include these as `notices-amd64.txt` and `notices-arm64.txt`.
- Nuvora Server includes the Java SMB reader. Its notices are in `/app/licenses/Media-folders.txt` and the adjacent Apache license. The server image includes Node.js, a Java runtime and Debian packages. See the architecture-specific SPDX inventories, the Node distribution license and `/usr/share/doc/*/copyright` in the image. PostgreSQL runs as a separate official container.
- External catalog, artwork, guide, addon and media services have their own terms. Their content is outside the Nuvora source license.

For source builds see `package-lock.json`, `apps/android/app/build.gradle.kts`, `packages/providers/smb/pom.xml` and `infrastructure/Dockerfile`. FFmpeg and mpv are used for development checks.
