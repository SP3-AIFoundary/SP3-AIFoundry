# SP3 Platform Service image (EPIC-12). Build context: the sp3-platform-service folder.
#   docker build -t sp3-platform-service:local sp3-platform-service
# Tests are NOT run here; the pipeline runs `mvn verify` before the image is built. No secret is copied into the image.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q -DskipTests package && cp target/sp3-platform-service-*.jar /build/app.jar

FROM eclipse-temurin:21-jre
RUN groupadd --system --gid 10001 sp3 && useradd --system --uid 10001 --gid sp3 --no-create-home --shell /usr/sbin/nologin sp3
WORKDIR /app
COPY --from=build /build/app.jar /app/app.jar
USER 10001:10001
ENV SPRING_PROFILES_ACTIVE=cloud \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError" \
    TZ=UTC
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
