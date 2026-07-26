# Build stage. Dependencies resolve in their own layer so source edits don't refetch them.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /workspace

COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies --quiet || true

COPY src src
# Tests are skipped here on purpose: they need a Docker daemon (Testcontainers), which is
# not available inside the build container. Run them on the host with ./gradlew test.
RUN ./gradlew --no-daemon bootJar -x test && \
    cp build/libs/*.jar /workspace/app.jar

FROM eclipse-temurin:17-jre
WORKDIR /app

# Non-root: the app needs no write access to anything but its own temp space.
RUN useradd --system --uid 10001 scheduler
COPY --from=build /workspace/app.jar app.jar
USER scheduler

EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
