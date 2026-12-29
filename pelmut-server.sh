#!/bin/sh
# Kurzer Befehl im Container: docker compose exec pelmut pelmut-server code
# Neben dem Speicher für die Daten braucht Java noch einmal rund 80 MB. Beides zusammen muss in die 256 MB aus compose.yaml passen.
exec java -XX:+UseSerialGC -XX:MaxRAMPercentage=50 -XX:MaxDirectMemorySize=24m -Xss512k -jar /app/pelmut-server.jar "$@"
