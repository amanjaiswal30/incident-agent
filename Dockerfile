# Builds every service once. SERVICE picks the jar, for example demo-system/order-api.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --no-daemon -q --version
COPY demo-system demo-system
COPY mcp-support mcp-support
COPY tools-server tools-server
COPY agent-service agent-service
COPY gateway gateway
COPY config config
RUN ./gradlew --no-daemon -q bootJar

FROM eclipse-temurin:17-jre
ARG SERVICE
RUN useradd --system app
USER app
COPY infra/dns.security /dns.security
COPY --from=build /src/${SERVICE}/build/libs/*.jar /app.jar
ENTRYPOINT ["java", "-Djava.security.properties=/dns.security", "-jar", "/app.jar"]
