# Single Spring Boot backend (M1/M2/M3/D). Build context: repository root.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp dependency:go-offline
COPY src src
# Tests already ran in CI on this commit; the image only packages the checked code.
RUN ./mvnw -B -ntp -DskipTests package && cp target/room-reservation-*.jar /app.jar

FROM eclipse-temurin:21-jre
ARG APP_VERSION=dev
ARG APP_COMMIT=unknown
ENV APP_VERSION=${APP_VERSION} APP_COMMIT=${APP_COMMIT} SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8080
LABEL org.opencontainers.image.revision=${APP_COMMIT} org.opencontainers.image.version=${APP_VERSION}
RUN useradd --system --uid 10001 app
USER app
COPY --from=build /app.jar /opt/app/app.jar
EXPOSE 8080
# Readiness is checked from the host by scripts/deploy/deploy.sh (the JRE image has no curl/wget).
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/opt/app/app.jar"]
