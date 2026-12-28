#!/bin/sh
# Kurzer Befehl im Container: docker compose exec pelmut pelmut-server code
exec java -XX:+UseSerialGC -XX:MaxRAMPercentage=60 -jar /app/pelmut-server.jar "$@"
