# syntax=docker/dockerfile:1
# Builds the SPA and serves it from Caddy. The Caddyfile is mounted by docker-compose.yml.
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY index.html vite.config.ts tsconfig.json tsconfig.app.json tsconfig.node.json ./
COPY public public
COPY src src
RUN npm run build

FROM caddy:2-alpine
COPY --from=build /app/dist /srv
