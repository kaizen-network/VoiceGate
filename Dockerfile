FROM eclipse-temurin:25.0.4_7-jdk AS build
WORKDIR /src
COPY . .
# The exec bit does not survive a checkout on Windows.
RUN chmod +x gradlew && ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx768m :relay:installDist

FROM eclipse-temurin:25.0.4_7-jre
RUN useradd --system --uid 10001 --no-create-home relay
COPY --from=build /src/relay/build/install/relay /app
COPY web /app/web
RUN mkdir /app/data && chown relay /app/data
VOLUME /app/data
USER relay
EXPOSE 8080
CMD ["/app/bin/relay"]
