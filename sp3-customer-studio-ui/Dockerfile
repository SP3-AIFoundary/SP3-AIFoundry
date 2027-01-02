# sp3-customer-studio-ui image (EPIC-12): static Angular build served by nginx, which also forwards /api/ to the API service so the browser sees ONE origin
# (no CORS). Build context: the sp3-customer-studio-ui folder.   docker build -t sp3-customer-studio-ui:local sp3-customer-studio-ui
# Runtime settings (no secrets): API_HOST (host name of the API service, e.g. sp3-api-xxxx.a.run.app), DNS_RESOLVER (default 8.8.8.8).

FROM node:22-alpine AS build
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginxinc/nginx-unprivileged:stable-alpine
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /build/dist/sp3-customer-studio-ui/browser /usr/share/nginx/html
ENV API_HOST="" DNS_RESOLVER="8.8.8.8" NGINX_ENVSUBST_FILTER="^(API_HOST|DNS_RESOLVER)$"
EXPOSE 8080
