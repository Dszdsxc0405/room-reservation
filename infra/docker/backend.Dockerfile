# Single Spring Boot backend. Build context includes target/ from the verified Maven job.
FROM eclipse-temurin:21-jre
ARG APP_VERSION=dev
ARG APP_COMMIT=unknown
ENV APP_VERSION=${APP_VERSION} APP_COMMIT=${APP_COMMIT} SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8080
LABEL org.opencontainers.image.revision=${APP_COMMIT} org.opencontainers.image.version=${APP_VERSION}
RUN useradd --system --uid 10001 app
USER app
COPY target/room-reservation-*.jar /opt/app/app.jar
EXPOSE 8080
# The JRE image has no curl/wget; check readiness from the host at /actuator/health/readiness.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/opt/app/app.jar"]
