# Multi-stage production build for Java 21 Spring Boot 3.4 SRM ERP API
FROM maven:3.9.9-eclipse-temurin-21-alpine AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S srm && adduser -S srm -G srm \
    && mkdir -p /var/lib/srm/documents \
    && chown -R srm:srm /var/lib/srm
WORKDIR /app
COPY --from=build --chown=srm:srm /app/target/srm-erp-backend-1.0.0.jar app.jar
USER srm
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/api/v1/health || exit 1
ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
