FROM docker.io/library/maven:3.9-eclipse-temurin-17 AS shares
WORKDIR /src
COPY packages/providers/smb .
RUN mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies -DoutputDirectory=/opt/nuvora-smb && javac -cp '/opt/nuvora-smb/*' -d /opt/nuvora-smb NuvoraShare.java

FROM docker.io/library/node:24-bookworm-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts
COPY tsconfig*.json LICENSE ./
COPY infrastructure/notices.mjs infrastructure/
COPY server server
COPY core core
COPY packages packages
COPY apps/web apps/web
COPY apps/admin-web apps/admin-web
RUN npm run build && npm prune --omit=dev --ignore-scripts

FROM docker.io/library/alpine:3.24
WORKDIR /app
ENV NODE_ENV=production NUVORA_HOME=/data NUVORA_HOST=0.0.0.0 NUVORA_PORT=8787
# Install only the runtimes. Keep npm in the build stage and preserve existing volume ownership.
RUN apk --no-cache upgrade && apk add --no-cache 'nodejs~24' icu-data-full openjdk17-jre-headless && \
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
