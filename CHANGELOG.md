# Pelmut-Server

Der Server zählt für sich. Eine neue Nummer gibt es nur, wenn sich an ihm etwas ändert, nicht bei jeder neuen App.

- **Dritte Stelle** (1.0.**1**): Fehler behoben. Einspielen, wenn es passt.
- **Zweite Stelle** (1.**1**.0): kann etwas Neues, das eine kommende App braucht. Vor der App einspielen.
- **Erste Stelle** (**2**.0.0): spricht anders mit der App (`/v2` in den Adressen). Der alte Weg muss weiterlaufen, solange ältere Apps ihn nutzen.

## 1.5.0

- **Einladungen laufen ab:** Die App legt eine Einladung verschlüsselt beim Server ab, der Link enthält nur noch, womit man sie abholt. Nach höchstens sieben Tagen, bei Partys mit deren Ende, löscht sie der Server. Sie lässt sich vorher zurückziehen und verschwindet mit ihrem Haushalt. Merkmal `invites`, Ablage im Ordner `invites`.

Vor App 0.31.0 einspielen. Ältere Apps merken nichts davon.

## 1.4.4

- **Kein Haushalt sperrt sich mehr aus:** Lud ein Gerät langsam hoch, während das letzte andere den Haushalt verließ, entstand er ohne Zugang neu. Danach wies der Server alle seine Geräte ab. Jetzt melden sie sich einfach neu an.
- Wer eine Anmeldung oder Löschung nur tröpfelnd schickt, belegt keinen Platz mehr, den andere brauchen.

Kein Zeitdruck: App und Server vertragen sich in jeder Kombination ab 1.0.0.

## 1.4.3

- **Verlassene Haushalte gehen früher:** Liegt für einen Haushalt nur der Stand eines einzigen Geräts da und ändert sich 30 Tage nichts, löscht ihn der Server (`PELMUT_KEEP_ALONE_DAYS`). Bisher waren es 180 Tage. Kommt das Gerät wieder, meldet es sich von selbst neu an.
- **Partys bleiben bis zu ihrem Ende.** Lag das Fest über 180 Tage in der Zukunft, konnte der Server ihre Daten vorher löschen.
- Meldete sich ein Haushalt nach dem Löschen neu an, konnte ein wartendes Gerät eine Änderung verpassen, bis die nächste kam.
- Im Protokoll eines offenen Servers steht „falsches Passwort“ nur noch, wenn es wirklich eins war, nicht bei jedem neuen Haushalt.
- `pelmut-server status` nennt auch die Haushalte mit nur einem Gerät. Nach einem gewollten Neustart steht nicht mehr „Failed“ im Protokoll.

Kein Zeitdruck: App und Server vertragen sich in jeder Kombination ab 1.0.0.

## 1.4.2

- **Langsame Geräte halten niemanden mehr auf.** Schon zwei Handys mit schlechtem Netz konnten einen kleinen Server für alle anderen anhalten, bis ihre Übertragung fertig war.
- **Fester Speicherbedarf:** Kommen viele große Stände zugleich an, bittet der Server um Geduld, statt ohne Arbeitsspeicher dazustehen. Hinaus gehen sie Stück für Stück.
- Ein Haushalt darf höchstens 32 Anfragen zugleich offen haben. Wartende Apps zählen nicht mit.
- Nur für offene Server: Die Grenze für neue Haushalte je Anschluss lässt sich mit IPv6 nicht mehr umgehen.
- `README.md` und `CHANGELOG.md` liegen jetzt auch im fertigen Paket.

Bitte bald einspielen, vor allem, wenn der Server aus dem Internet erreichbar ist. Die App braucht dafür kein Update.

## 1.4.1

- Schlägt das gesammelte Speichern oder das stündliche Aufräumen einmal fehl, steht das im Protokoll, und der nächste Versuch folgt von selbst. In seltenen Fällen lief beides bisher erst nach einem Neustart weiter.

Kein Zeitdruck: App und Server vertragen sich in jeder Kombination ab 1.0.0.

## 1.4.0

- **Partys im Voraus:** Ein Haushalt auf Zeit darf bis zu 215 Tage im Voraus enden statt 32, also sechs Monate Vorlauf und einen Monat Dauer. Merkmal `party-dates`. Liegt das Ende noch weiter weg, antwortet der Server mit 400 (`date`).
- **Weniger Schreiben:** Geänderte Stände sammelt der Server bis zu fünf Minuten im Arbeitsspeicher und schreibt dann nur den neuesten. Das schont SSD und Speicherkarte. Abgeglichen wird trotzdem sofort. Beim Beenden speichert er alles. Fällt der Strom aus, laden die Geräte Fehlendes neu hoch. Abstand: `PELMUT_SAVE_SECONDS`, mit `0` schreibt er wie bisher sofort. Anmelden, Löschen und Auflösen stehen immer sofort auf der Platte.
- **Mitwachsen:** `PELMUT_MAX_HOUSEHOLDS=auto` und `PELMUT_MAX_TOTAL_MB=auto` richten sich nach dem Platz. Ist nur noch ein Fünftel der Platte frei (auf großen Platten 2 GB), nimmt der Server keine neuen Haushalte auf, unter einem Zwanzigstel (512 MB) auch keine größeren Stände.
- **Strengere Grenzen, nur für offene Server:** 10 statt 100 neue Haushalte je Anschluss und Tag (`PELMUT_NEW_PER_DAY`), davon höchstens 3 Partys (`PELMUT_NEW_PARTIES_PER_DAY`). Partys belegen zusammen höchstens ein Viertel (`PELMUT_PARTY_PERCENT`).
- **`pelmut-server status`** zeigt Haushalte, Partys und freien Platz und warnt, wenn es eng wird. Die Warnung steht auch im Protokoll.
- **`pelmut-server code`** nennt unter dem QR-Code auch den Link dazu.

Kein Zeitdruck: App und Server vertragen sich in jeder Kombination ab 1.0.0.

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
