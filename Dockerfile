# syntax=docker/dockerfile:1

# ---- 1. Build the dashboard (React + Vite) ------------------------------------------
# Base images are digest-pinned; refresh digests deliberately via `docker buildx imagetools inspect <tag>`.
FROM node:22-alpine@sha256:83d923b3c7447fd998cbada9d918d67f64efc7375a104f4ce681f0e8cd496400 AS frontend
# Build the shared SDK first: the dashboard depends on @auctora/sdk via file:../sdks/typescript.
WORKDIR /build/sdks/typescript
COPY sdks/typescript/package.json sdks/typescript/package-lock.json sdks/typescript/tsconfig.json ./
COPY sdks/typescript/src ./src
RUN npm ci --no-audit --no-fund && npm run build
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

# ---- 2. Build the API server and bundle the dashboard into the jar ------------------
FROM maven:3.9-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS backend
WORKDIR /build/backend
COPY backend/pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY backend/src ./src
# The Maven build copies ../frontend/dist into the jar's static resources, so the
# runtime image serves both the API and the dashboard from a single process.
COPY --from=frontend /build/frontend/dist ../frontend/dist
RUN mvn -B -q -DskipTests package

# ---- 3. Runtime image ---------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
RUN addgroup -S auctora \
    && adduser -S -G auctora -h /app auctora \
    && chown -R auctora:auctora /app
WORKDIR /app
COPY --from=backend --chown=auctora:auctora /build/backend/target/auctora-*.jar /app/auctora.jar
USER auctora
EXPOSE 8080
# Extra JVM flags, e.g. JAVA_OPTS="-XX:MaxRAMPercentage=75"
ENV JAVA_OPTS=""
HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/auctora.jar"]
