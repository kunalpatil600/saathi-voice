# Saathi backend (Kotlin + Ktor). Built from the repository root: docker compose build (see docker-compose.yml).

# ---- build: the backend and the shared protocol, without the Android app ----
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
ENV SAATHI_SKIP_ANDROID=true \
    GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.jvmargs=-Xmx1536m"
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
RUN chmod +x gradlew && ./gradlew --version
COPY protocol ./protocol
COPY backend ./backend
RUN ./gradlew :backend:installDist -x test --no-daemon

# ---- run ----
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/backend/build/install/backend ./
# App notes Maya's AI agent reads (content/apps/*.md).
COPY content ./content
ENV PORT=8080
EXPOSE 8080
CMD ["bin/backend"]
