FROM node:22-alpine AS build
ARG VITE_ENABLE_EXPERIMENTAL_FILES=false
ENV VITE_ENABLE_EXPERIMENTAL_FILES=$VITE_ENABLE_EXPERIMENTAL_FILES
ARG VITE_ENABLE_SHARING=false
ENV VITE_ENABLE_SHARING=$VITE_ENABLE_SHARING
WORKDIR /app
COPY package*.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
