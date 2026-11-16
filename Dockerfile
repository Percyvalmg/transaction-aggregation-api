# syntax=docker/dockerfile:1

# One build stage compiles the whole reactor once. The four runtime images copy their jar from it,
# so a first `docker compose up` does not compile four times. The Maven repository and the Maven
# distribution fetched by the wrapper live in a BuildKit cache mount.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -ntp -Dmaven.test.skip=true -pl '!e2e-tests' package \
    && mkdir /out \
    && for module in mock-sources ingestion-service categoriser-service query-api; do \
         cp "$module/target/$module.jar" /out/; \
       done

# One runtime stage; MODULE selects the application:
#   docker build --build-arg MODULE=query-api .
FROM eclipse-temurin:25-jre AS runtime
ARG MODULE
RUN test -n "$MODULE" || { echo "Build argument MODULE is required" >&2; exit 1; }
RUN groupadd --system --gid 10001 txagg \
    && useradd --system --uid 10001 --gid txagg --no-create-home --shell /usr/sbin/nologin txagg
WORKDIR /app
COPY --from=build /out/${MODULE}.jar /app/app.jar
USER 10001:10001
EXPOSE 8080
# JAVA_OPTS, not JAVA_TOOL_OPTIONS: the JVM announces the latter with a line that is not JSON.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
