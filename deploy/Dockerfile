FROM node:24-bookworm-slim AS web
WORKDIR /web
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/index.html frontend/vite.config.js ./
COPY frontend/src ./src
RUN npm run build

FROM eclipse-temurin:21-jdk-jammy AS build
# The wrapper pins the ZIP checksum and falls back to tar.gz without unzip.
# Prefer curl with refreshed CA certificates because Cloudflare intermittently blocks jammy wget.
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates curl unzip \
    && apt-get purge -y wget && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY backend/.mvn ./.mvn
COPY backend/mvnw backend/pom.xml ./
COPY backend/src/main ./src/main
COPY --from=web /web/dist ./src/main/resources/static
RUN (MVNW_VERBOSE=true sh mvnw --version || (sleep 5 && MVNW_VERBOSE=true sh mvnw --version) || (sleep 15 && MVNW_VERBOSE=true sh mvnw --version)) \
    && sh mvnw -B -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg curl ca-certificates && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app/target/*.jar /app/service.jar
USER 10001:10001
EXPOSE 8443
HEALTHCHECK --interval=30s --timeout=8s --start-period=90s --retries=3 CMD curl -fsS --max-time 6 --resolve "$JG_DOMAIN:8443:127.0.0.1" "https://$JG_DOMAIN:8443/api/v1/health" || exit 1
ENTRYPOINT ["java","-XX:MaxRAMPercentage=65","-jar","/app/service.jar","--spring.profiles.active=prod"]
