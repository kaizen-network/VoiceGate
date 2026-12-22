FROM eclipse-temurin:25.0.5.1_2-jdk AS build
WORKDIR /src
COPY . .
# The exec bit does not survive a checkout on Windows.
RUN chmod +x gradlew && ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx768m :relay:installDist

FROM eclipse-temurin:25.0.5.1_2-jre
RUN useradd --system --uid 10001 --no-create-home relay
COPY --from=build /src/relay/build/install/relay /app
COPY web /app/web
RUN mkdir /app/data && chown relay /app/data
VOLUME /app/data
USER relay
EXPOSE 8080
# A fixed heap, so the relay stays small even where no memory limit is set. Raise it for more than a few hundred pages at once.
ENV JAVA_OPTS="-Xmx384m -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${PORT:-8080}"]
CMD ["/app/bin/relay"]
