# syntax=docker/dockerfile:1
# The image of the OpenDevTrack back end, built from the sources (stack/README.md).
#
#   docker build -t opendevtrack-backend backend
#
# With a jar already built (CI, issue #47: Maven there runs with the dependencies of actions/setup-java, while the cache
# mount below is empty on every runner and Maven Central answers 429), the image takes it from the build context
# "dist", a directory with app.jar, and Maven does not run:
#   docker build --build-arg JAR=prebuilt --build-context dist=<dir> -t opendevtrack-backend backend
ARG JAR=build

FROM maven:3.9.11-eclipse-temurin-25 AS build
WORKDIR /src
# .mvn/maven.config: longer retries when Maven Central answers 429 (issue #44)
COPY .mvn .mvn
COPY pom.xml .
COPY src src
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -q -B package -DskipTests \
    && cp "$(ls target/opendevtrack-backend-*.jar | grep -vE -- '-(sources|javadoc)\.jar$' | head -1)" /app.jar

FROM scratch AS prebuilt
COPY --from=dist app.jar /app.jar

FROM ${JAR} AS jar

FROM eclipse-temurin:25-jre
RUN groupadd --system odt && useradd --system --gid odt --home /app odt
WORKDIR /app
COPY --from=jar /app.jar app.jar
USER odt
# Structured logs (ASVS 1.7.1, 7.3.1): one JSON object a line in the Elastic Common Schema, which a central log
# system reads as it is and in which a line break of a logged value stays escaped. A plain run of the jar keeps text.
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
