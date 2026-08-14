# Multi-stage: the JDK and the Maven cache never reach the runtime image.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

# Dependency layer cached separately from source, so a code change does not
# re-download the world.
COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src ./src
RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app

# Non-root. A container that does not need root should not have it.
RUN groupadd -r enginedoc && useradd -r -g enginedoc enginedoc \
 && apt-get update && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

COPY --from=build /build/target/enginedoc-1.0.0.jar app.jar
COPY sample-docs ./sample-docs

RUN chown -R enginedoc:enginedoc /app
USER enginedoc

EXPOSE 8080

# Container-aware heap sizing rather than a hardcoded -Xmx.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"

HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD curl -sf http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar app.jar"]
