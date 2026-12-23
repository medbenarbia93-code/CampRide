# Application Angular compilée dans l'image (aucun Node requis sur la machine), servie par Nginx.
FROM node:24-alpine AS build
WORKDIR /app
ENV NG_CLI_ANALYTICS=false NG_BUILD_MAX_WORKERS=2
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginx:1.28-alpine
# GATEWAY_URL et KEYCLOAK_URL (adresses publiques vues du navigateur) sont lues au démarrage : une image, tous les environnements.
ENV GATEWAY_URL=http://localhost:18080 KEYCLOAK_URL=http://localhost:18180
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist/campride-frontend/browser /usr/share/nginx/html
EXPOSE 8080
