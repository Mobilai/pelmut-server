# Pelmut-Server

Der Server zählt für sich. Eine neue Nummer gibt es nur, wenn sich an ihm etwas ändert, nicht bei jeder neuen App.

- **Dritte Stelle** (1.0.**1**): Fehler behoben. Einspielen, wenn es passt.
- **Zweite Stelle** (1.**1**.0): kann etwas Neues, das eine kommende App braucht. Vor der App einspielen.
- **Erste Stelle** (**2**.0.0): spricht anders mit der App (`/v2` in den Adressen). Der alte Weg muss weiterlaufen, solange ältere Apps ihn nutzen.

## 1.3.0

- Der Server ist jetzt Open Source, unter der AGPL-3.0: https://github.com/Mobilai/pelmut-server
- Der Server nennt seine Version und was er kann, in `/v1/health` und in jeder Antwort (`X-Pelmut-Server`, `X-Pelmut-Features`). Die bisherigen Kopfzeilen bleiben, ältere Apps merken nichts davon.
- Er lässt sich ohne das übrige Projekt bauen und prüfen, auch als Image für x86 und ARM mit 64 Bit.
- `compose.yaml` erwartet ein fertiges Image. Selbst bauen geht mit `-f compose.yaml -f compose.bauen.yaml`. Alle Einstellungen aus der `.env` gelten jetzt auch im Container.
- Entfallen: `/v1/beta`, `PELMUT_BETA_ORIGIN` und der Befehl `beta`. Das Formular dazu gibt es seit dem 26.12.2026 nicht mehr.

Kein Zeitdruck: App und Server vertragen sich in jeder Kombination ab 1.0.0.

## 1.2.0

- Wer eine Party angelegt hat, kann sie für alle auflösen: `DELETE /v1/households/<h>` mit dem Geheimnis im Inhalt. Das Kennzeichen dazu kommt bei der ersten Anmeldung mit (`&owner=`).
- Der Server löscht dann sofort alle Stände und behält nur einen Vermerk (Zugang, Ende, Geheimnis) bis acht Tage nach dem Ende. Jede weitere Anfrage beantwortet er mit 410 und dem Geheimnis. Der Vermerk übersteht Neustarts und zählt als ein Haushalt.
- Bei so angelegten Partys löscht `DELETE` ohne Geheimnis nichts mehr (403). Für alle anderen Haushalte bleibt es wie bisher.
- Einen Tag nach dem Ende sind wie bisher alle Stände weg. Bei Partys mit Kennzeichen bleibt die Anmeldung noch sieben Tage länger, damit sich die Party auch dann noch auflösen lässt.

Vor App 0.22.14 einspielen. Neue App und alter Server vertragen sich trotzdem: Dann hinterlegt die App den Befehl verschlüsselt zwischen den Ständen.

## 1.1.0

- Party-Haushalte dürfen bis zu 50 Geräte haben statt 20 (`PELMUT_MAX_PARTY_DEVICES`). Das nutzen Apps ab 0.78.0, ältere bekommen wie bisher 20.
- Einen Tag nach dem Ende löscht der Server den Party-Haushalt ganz. Bisher blieb er bis zu 180 Tage liegen.

Vor App 0.78.0 einspielen. Neue App und alter Server vertragen sich trotzdem, dann bleibt es bei 20 Geräten.

## 1.0.0

Erste eigene Nummer. Tut dasselbe wie die Fassung aus Pelmut 0.73.0 bis 0.77.0, aktualisieren ist nicht nötig.

## 0.2.1

- Nimmt Anmeldungen zum Test von der Webseite an (`/v1/beta`), nur mit `PELMUT_BETA_ORIGIN`. Der Befehl `beta` zeigt und löscht sie.

## 0.2.0

- Mit `PELMUT_OPEN=true` melden sich Haushalte selbst an. Dazu kommen Grenzen für Anmeldungen, Anfragen und Speicherplatz.
- Neue Befehle: `haushalte`, `sperren` und `freigeben`. Eine Sperre gilt ohne Neustart.

## 0.1.3

- Kopfzeilen und Schlüsselableitung heißen Pelmut. Apps mit dem alten Namen darin können sich nicht mehr verbinden, also Server und Apps zusammen aktualisieren.
- Die alten Variablen `PAKKA_…` gelten nicht mehr, nur noch `PELMUT_…`.

## 0.1.2

- Programm, Dienst und Variablen heißen `pelmut-server` und `PELMUT_…`. Die alten Variablen `PAKKA_…` gelten vorerst weiter.

## 0.1.1

- Gäste bekommen ein eigenes Passwort, das nur für ihren Haushalt gilt. Es wird aus dem Serverpasswort berechnet, ein neues macht alle Gastpasswörter ungültig.

## 0.1.0

- Erste Fassung: Geräte legen verschlüsselte Datenstände ab und holen die der anderen. Der Server kann sie nicht lesen.
- Was 180 Tage niemand ändert, wird gelöscht (heute `PELMUT_KEEP_DAYS`).
