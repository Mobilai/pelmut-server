# Baut den Server aus dem Quelltext: docker build -t pelmut-server .
# Das Jar ist auf jedem Prozessor gleich, deshalb läuft der Bau immer auf dem des Rechners.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /src
COPY gradlew ./
COPY gradle ./gradle
COPY build.gradle.kts settings.gradle.kts VERSION LICENSE ./
COPY src ./src
RUN ./gradlew serverJar --no-daemon --console=plain

# ---- Laufzeit ----
FROM eclipse-temurin:21-jre-alpine
LABEL org.opencontainers.image.title="Pelmut-Server" \
      org.opencontainers.image.description="Abgleich für Pelmut, die Einkaufsliste mit Vorrat. Sieht nur Verschlüsseltes." \
      org.opencontainers.image.licenses="AGPL-3.0-only" \
      org.opencontainers.image.url="https://pelmut.app/server"
COPY --from=build /src/build/dist/pelmut-server.jar /app/pelmut-server.jar
COPY LICENSE /app/LICENSE
COPY --chmod=755 pelmut-server.sh /usr/local/bin/pelmut-server
RUN adduser -D -H -u 10001 pelmut && mkdir /data && chown pelmut:pelmut /data
USER pelmut
ENV PELMUT_DATA=/data
VOLUME /data
EXPOSE 47480
HEALTHCHECK --interval=60s --timeout=10s --start-period=30s CMD ["pelmut-server", "health"]
ENTRYPOINT ["pelmut-server"]
