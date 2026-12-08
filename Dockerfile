# In a full CI/CD pipeline this would be a multi-stage build (maven -> jre). To ensure
# out-of-the-box local execution without downloading massive base images, the jar is built on the
# host (`make verify`) and this image only packages the runtime - a deliberate Run Lean choice.
FROM eclipse-temurin:21-jre-jammy

WORKDIR /app

# `make verify` produces this jar; Docker never compiles anything.
COPY target/payment-gateway-1.0.0-SNAPSHOT.jar app.jar

# Run as a non-root user: the process only needs read access to the jar.
RUN useradd -m appuser && chown -R appuser:appuser /app
USER appuser

EXPOSE 8090

# Liveness is probed by docker compose against /actuator/health (see docker-compose.yml). The jammy
# image already ships wget, so no package is installed just for the healthcheck.
ENTRYPOINT ["java", "-jar", "app.jar"]
