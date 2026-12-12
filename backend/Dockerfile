# ------------------------------------------------------------------------------
# Stage 1: Build stage
# ------------------------------------------------------------------------------
FROM maven:3.9.6-eclipse-temurin-21-alpine AS builder

WORKDIR /build

# Copy pom.xml and pre-fetch dependencies for Docker layer caching
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source code and build production jar (skip tests for quick container build)
COPY src ./src
RUN mvn clean package -DskipTests -B

# ------------------------------------------------------------------------------
# Stage 2: Runtime stage
# ------------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Create a non-privileged application user for security
RUN addgroup -S ragchat && adduser -S ragchat -G ragchat

# Copy the built jar from builder stage
COPY --from=builder /build/target/*.jar app.jar

# Create persistent data directory and set directory ownership for non-root user
RUN mkdir -p /app/data && chown -R ragchat:ragchat /app
USER ragchat

# Default environment variables
ENV SPRING_PROFILES_ACTIVE=prod \
    SERVER_PORT=8080

EXPOSE 8080

# Healthcheck to verify Spring Boot Actuator endpoint
HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
  CMD wget --quiet --tries=1 --spider http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-Djava.security.egd=file:/dev/./urandom", "-jar", "app.jar"]
