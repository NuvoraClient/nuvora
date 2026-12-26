FROM docker.io/library/maven:3.9-eclipse-temurin-17 AS shares
WORKDIR /src
COPY packages/providers/smb .
RUN mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies -DoutputDirectory=/opt/nuvora-smb && javac -cp '/opt/nuvora-smb/*' -d /opt/nuvora-smb NuvoraShare.java

FROM docker.io/library/node:24-bookworm-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts
COPY tsconfig*.json LICENSE ./
COPY infrastructure/notices.mjs infrastructure/assets.mjs infrastructure/
COPY server server
COPY core core
COPY packages packages
COPY apps/android/app/src/main/res/font/manrope.ttf apps/android/app/src/main/res/font/
COPY apps/android/app/src/main/assets/licenses/Manrope-OFL.txt apps/android/app/src/main/assets/licenses/
COPY apps/web apps/web
COPY apps/admin-web apps/admin-web
RUN npm run build && npm prune --omit=dev --ignore-scripts

FROM docker.io/library/alpine:3.24 AS sqlite
# Alpine's Node 24 links libsqlite3 even for PostgreSQL servers. Build only the
# library, without the FTS5 extension affected by CVE-2026-154739 and -154740.
# Pinned upstream 3.55 maintenance snapshot, pending an Alpine security update.
WORKDIR /src
RUN apk add --no-cache build-base curl tcl
RUN curl -fsSL --retry 3 https://codeload.github.com/sqlite/sqlite/tar.gz/aed5a1e0714c5042478f2a52674362bc219bb75f -o sqlite.tar.gz && \
    echo "99166d3e9321b8e7307bd73d2c7cb08e134528d10659ff0a3f631f6c9c54b5c9  sqlite.tar.gz" | sha256sum -c - && \
    tar -xzf sqlite.tar.gz --strip-components=1 && test "$(cat VERSION)" = 3.55.1
RUN ./configure --disable-fts5 --disable-tcl && make sqlite3.c && \
    mkdir -p /pkg/usr/lib && \
    cc -Os -fPIC -shared -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
       -DSQLITE_ENABLE_COLUMN_METADATA -DSQLITE_ENABLE_SESSION -DSQLITE_ENABLE_PREUPDATE_HOOK \
       -Wl,-z,relro,-z,now,-soname,libsqlite3.so.0 -s sqlite3.c -o /pkg/usr/lib/libsqlite3.so.0 -lm && \
    apk mkpkg --files /pkg --output /sqlite-libs.apk \
       --info name:sqlite-libs --info origin:sqlite --info version:3.55.1_pre20261224-r0 \
       --info 'description:SQLite runtime without FTS5' --info license:blessing \
       --info url:https://sqlite.org/src/info/d684b2a568c19355 \
       --info depends:musl --info provides:so:libsqlite3.so.0=3.55.1

FROM docker.io/library/alpine:3.24
WORKDIR /app
ENV NODE_ENV=production NUVORA_HOME=/data NUVORA_HOST=0.0.0.0 NUVORA_PORT=8787
# Only the locally built APK is unsigned. Keep repository signature checks on
# for all network installs and keep the package visible to inventory scanners.
RUN --mount=type=bind,from=sqlite,source=/sqlite-libs.apk,target=/tmp/sqlite-libs.apk \
    apk --no-cache upgrade && \
    apk add --no-network --allow-untrusted /tmp/sqlite-libs.apk && \
    apk add --no-cache 'nodejs~24' icu-data-full openjdk17-jre-headless && \
    addgroup -g 1000 node && adduser -D -u 1000 -G node node && \
    mkdir -p /data/backups && chown -R node:node /data
COPY --from=shares /opt/nuvora-smb /opt/nuvora-smb
COPY LICENSE ./
COPY apps/android/app/src/main/assets/licenses licenses
COPY --from=build /app/package.json ./
COPY --from=build /app/node_modules node_modules
COPY --from=build /app/dist dist
COPY --from=build /usr/local/LICENSE /usr/local/LICENSE
USER node
EXPOSE 8787
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s CMD node -e "fetch('http://127.0.0.1:'+process.env.NUVORA_PORT+'/health').then(r=>process.exit(r.ok?0:1))"
CMD ["node","dist/server/main.js"]
