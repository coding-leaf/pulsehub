# syntax=docker/dockerfile:1

FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build

COPY apps/api-java/pom.xml ./pom.xml
RUN mvn -B -q dependency:go-offline

COPY apps/api-java/src ./src
RUN mvn -B -DskipTests package \
    && cp target/pulsehub-api-*.jar /build/app.jar

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S pulsehub \
    && adduser -S -G pulsehub -H -s /sbin/nologin pulsehub

COPY --from=builder --chown=pulsehub:pulsehub /build/app.jar /app/app.jar

USER pulsehub
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/api/v1/health >/dev/null 2>&1 || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
