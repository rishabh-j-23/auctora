# syntax=docker/dockerfile:1

# ---- 1. Build the dashboard (React + Vite) ------------------------------------------
FROM node:22-alpine AS frontend
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

# ---- 2. Build the API server and bundle the dashboard into the jar ------------------
FROM maven:3.9-eclipse-temurin-21 AS backend
WORKDIR /build/backend
COPY backend/pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY backend/src ./src
# The Maven build copies ../frontend/dist into the jar's static resources, so the
# runtime image serves both the API and the dashboard from a single process.
COPY --from=frontend /build/frontend/dist ../frontend/dist
RUN mvn -B -q -DskipTests package

# ---- 3. Runtime image ---------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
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
