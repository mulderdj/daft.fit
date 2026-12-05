# Soigneur Studio: build the static app, then serve it with Caddy.
#
# The container only serves files. Bluetooth (Web Bluetooth) and ANT+ (Web
# Serial, USB stick) run in the browser on the computer you ride with, so
# the radios/USB stick belong on that computer, not on the Docker host.
# Browsers only allow those APIs on https:// or http://localhost, which is
# why Caddy also serves HTTPS.

FROM node:22-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
# the desktop app's Electron isn't needed to build the web app
ENV ELECTRON_SKIP_BINARY_DOWNLOAD=1
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# the web app (the default target)
FROM caddy:2-alpine AS web
COPY Caddyfile /etc/caddy/Caddyfile
COPY --from=build /app/dist /srv
EXPOSE 8080 8443
