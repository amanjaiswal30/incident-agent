# Builds either service: MODULE is order-api or order-worker.
FROM eclipse-temurin:17-jdk AS build
ARG MODULE
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY demo-system demo-system
RUN ./gradlew --no-daemon -q ":demo-system:${MODULE}:bootJar" \
    && cp demo-system/${MODULE}/build/libs/*.jar /app.jar

FROM eclipse-temurin:17-jre
RUN useradd --system app
USER app
COPY --from=build /app.jar /app.jar
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app.jar"]
