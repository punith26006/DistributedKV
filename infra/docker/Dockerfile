FROM maven:3.9.11-eclipse-temurin-21@sha256:6fdc855a6ed81d288ca7ca37ac6ff5e9308b612485c0801d70b25a858c83d237 AS build
ARG MAVEN_GOALS=package
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN --mount=type=cache,target=/root/.m2/repository mvn -B ${MAVEN_GOALS}

FROM eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f
RUN groupadd --gid 10001 kv && useradd --uid 10001 --gid kv --no-create-home kv \
    && install -d -o 10001 -g 10001 /data
WORKDIR /app
COPY --from=build /build/target/distributed-kv-0.1.0.jar /app/distributed-kv.jar
USER 10001:10001
ENV KV_BIND=0.0.0.0 KV_WAL=/data/node.wal JAVA_TOOL_OPTIONS="-Xms32m -Xmx192m -XX:+ExitOnOutOfMemoryError"
EXPOSE 7411 7412 7413
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=5s --timeout=3s --start-period=20s \
  CMD ["bash", "-ec", "exec 3<>/dev/tcp/127.0.0.1/${KV_HTTP_PORT:-7413}; printf 'GET /live HTTP/1.0\r\n\r\n' >&3; read -r version status rest <&3; test \"$status\" = 200"]
ENTRYPOINT ["java", "-jar", "/app/distributed-kv.jar"]
CMD ["server"]
