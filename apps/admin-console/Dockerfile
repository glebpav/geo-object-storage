FROM node:24-alpine AS build
WORKDIR /src
COPY apps/admin-console/package*.json ./
RUN npm ci
COPY apps/admin-console/index.html apps/admin-console/tsconfig.json ./
COPY apps/admin-console/src ./src
COPY apps/admin-console/public ./public
ARG VITE_IDENTITY_URL=https://localhost:18447
ARG VITE_CONTROL_URL=https://localhost:18443
RUN npm run build

FROM nginx:stable-alpine
COPY apps/admin-console/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
