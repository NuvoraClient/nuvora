FROM docker.io/library/node:24.22.2-bookworm-slim AS dashboard
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts
COPY tsconfig.json LICENSE ./
COPY infrastructure/notices.mjs infrastructure/assets.mjs infrastructure/
COPY apps/android/app/src/main/res/font/manrope.ttf apps/android/app/src/main/res/font/
COPY apps/android/app/src/main/assets/licenses/Manrope-OFL.txt apps/android/app/src/main/assets/licenses/
COPY apps/web apps/web
COPY apps/admin-web apps/admin-web
COPY core core
COPY packages packages
RUN npm run build:web

FROM docker.io/library/alpine:3.24.4 AS server
# The openssl crate supports LibreSSL for the streaming backup envelope.
# Use the same Alpine branch and ABI in both stages. HTTP clients use rustls.
RUN apk add --no-cache rustup build-base pkgconf libressl-dev
WORKDIR /src
COPY rust-toolchain.toml .
ENV PATH="/root/.cargo/bin:$PATH"
RUN rustup-init -y --no-modify-path --default-toolchain "$(awk -F'"' '/^channel/{print $2}' rust-toolchain.toml)" --profile minimal
ENV RUSTFLAGS="-C target-feature=-crt-static -C link-self-contained=no"
COPY Cargo.toml Cargo.lock ./
COPY core/rust core/rust
COPY packages/database/rust packages/database/rust
COPY packages/database/migrations packages/database/migrations
COPY packages/iptv/rust packages/iptv/rust
COPY packages/providers/rust packages/providers/rust
COPY server/Cargo.toml server/
COPY server/src server/src
RUN cargo build -j 6 --release --locked -p nuvora-server && \
    readelf -l target/release/nuvora-server | grep -F 'ld-musl' && \
    readelf -d target/release/nuvora-server | grep -F '[libcrypto.so.57]'

FROM server AS notices
RUN apk add --no-cache nodejs && cargo fetch --locked --target "$(rustc -vV | sed -n 's/^host: //p')"
COPY infrastructure/rust-notices.mjs infrastructure/
COPY infrastructure/licenses infrastructure/licenses
COPY --from=dashboard /src/dist/web/THIRD_PARTY.txt .
RUN node infrastructure/rust-notices.mjs "$(rustc -vV | sed -n 's/^host: //p')" THIRD_PARTY.txt rust-sbom.cdx.json

# Install just the runtime dependencies. Keep the Alpine identity, package
# inventory and trust store so operators and scanners can verify the image.
FROM docker.io/library/alpine:3.24.4 AS runtime
RUN mkdir -p /runtime/etc/apk /runtime/data/backups /runtime/tmp && \
    cp -r /etc/apk/keys /etc/apk/repositories /runtime/etc/apk/ && \
    apk add --no-cache --root /runtime --initdb --no-scripts \
      alpine-release ca-certificates-bundle libgcc libressl4.3-libcrypto && \
    chown -R 1000:1000 /runtime/data && chmod 700 /runtime/data/backups && chmod 1777 /runtime/tmp

FROM scratch
COPY --from=runtime /runtime/ /
WORKDIR /srv
ENV NUVORA_HOME=/data NUVORA_HOST=0.0.0.0 NUVORA_PORT=8787
COPY LICENSE Cargo.lock ./
COPY --from=dashboard /src/dist/web/ dist/web/
COPY --from=notices /src/THIRD_PARTY.txt dist/web/
COPY --from=notices /src/rust-sbom.cdx.json .
COPY --from=server /src/target/release/nuvora-server /srv/server
USER 1000:1000
EXPOSE 8787
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s CMD ["/srv/server","healthcheck"]
CMD ["/srv/server"]
