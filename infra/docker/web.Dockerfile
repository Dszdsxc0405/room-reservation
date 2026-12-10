# Vue build served by nginx; /api and /actuator are proxied to the backend service. Context: repository root.
FROM node:24.12.0-bookworm-slim AS build
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web/ ./
RUN npm run build-only

FROM nginx:1.27-alpine
ARG APP_COMMIT=unknown
LABEL org.opencontainers.image.revision=${APP_COMMIT}
COPY infra/docker/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /web/dist /usr/share/nginx/html
EXPOSE 80
