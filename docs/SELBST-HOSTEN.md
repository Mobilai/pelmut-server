# Pelmut-Server selbst betreiben

**Brauchst du das?** Wahrscheinlich nicht. Im selben WLAN gleichen sich eure Geräte direkt ab. Damit es auch unterwegs klappt, liegt
eine verschlüsselte Kopie auf dem voreingestellten Pelmut-Server. Lesen kann er sie nicht, und einrichten musst du nichts.
Ein eigener Server ist etwas für dich, wenn auch die verschlüsselte Kopie nur über deinen eigenen Rechner laufen soll.

- **Der Server ist nur für den Abgleich da.** Er ist keine Sicherung und keine Webseite, auf der du deine Listen siehst. Pelmut
  funktioniert auch ohne ihn.
- **Partys laufen von sich aus über den Pelmut-Server,** weil Gäste dort nur die Einladung brauchen. Wer möchte, wählt beim Anlegen
  den eigenen (ab Pelmut 0.24.1 auf Android, 0.25.1 am PC).

**Der Weg in Kürze:** Server starten (Abschnitt 3), einen Zugang wählen und einrichten (2 und 4), App verbinden (5).
Plane eine halbe Stunde ein. Du solltest wissen, wie man im Terminal Befehle eingibt und eine Datei bearbeitet.

## 1. Was du brauchst

| Was | Genauer | Kosten |
| --- | --- | --- |
| Einen Rechner, der dauerhaft läuft | NAS, Raspberry Pi (64 Bit), Mini-PC oder gemieteter Server. 256 MB freier Arbeitsspeicher und 1 GB Platte reichen | Strom |
| Docker mit Compose **oder** Java 21 | Docker ist der einfachere Weg | keine |
| Einen Weg vom Handy zum Server | siehe Abschnitt 2, das ist die wichtigste Entscheidung | meist keine, bei Weg C und E eine Domain |
| Auf **jedem** Gerät im Haushalt | Pelmut ab 0.24.0, am PC ab 0.25.0, und bei Weg A und B die VPN-App | keine |
| Eine richtig gehende Uhr | auf Server und Geräten, höchstens zehn Minuten Abweichung | keine |

Nicht nötig sind eine feste IP-Adresse, eine Datenbank oder ein Konto bei Pelmut. Offene Ports im Router braucht nur Weg E,
bei Weg B richtet der Router sie selbst ein.

**Muss das VPN immer an sein?** Nein. Pelmut arbeitet ohne Verbindung ganz normal weiter und holt den Abgleich nach, sobald
der Server wieder erreichbar ist. Damit die Liste unterwegs aktuell ist, muss das VPN aber in diesem Moment verbunden sein.
Bequem ist es deshalb, es einfach eingeschaltet zu lassen.

## 2. Wie erreichen die Geräte den Server?

| Weg | Unterwegs | VPN-App auf jedem Gerät | Eigene Domain | Wer kann den Server ansprechen? | Aufwand |
| --- | --- | --- | --- | --- | --- |
| **A: Tailscale** | ja | ja | nein | nur deine Geräte | gering |
| **B: WireGuard**, z. B. in der FRITZ!Box | ja | ja | nein | nur deine Geräte | mittel |
| **C: Cloudflare Tunnel** | ja | nein | ja | das ganze Internet | mittel |
| **D: Tailscale Funnel** | ja | nein | nein | das ganze Internet | gering |
| **E: Eigene https-Adresse** | ja | nein | ja | das ganze Internet | hoch |
| **F: Nur Heimnetz** | nein, erst wieder zu Hause | nein | nein | nur dein Heimnetz | sehr gering |

**Welcher passt?**

- Du willst es so abgeschottet wie möglich: **A**. Ohne fremden Dienst dazwischen: **B**.
- Nicht jeder im Haushalt will eine VPN-App: **C**, wenn du schon eine Domain hast, sonst **D**.
- Du betreibst ohnehin Caddy, nginx oder Traefik mit Zertifikat: **E**.
- Es genügt, wenn sich alles zu Hause abgleicht: **F**. Oft brauchst du dann gar keinen Server, denn im selben WLAN gleichen sich die
  Geräte auch direkt ab. Der Server hilft nur, wenn sie nie gleichzeitig an sind.

**Gut zu wissen bei A und B (VPN)**

- **Android erlaubt nur ein VPN gleichzeitig.** Wer schon eines nutzt, etwa von der Uni oder der Arbeit, muss jeweils umschalten.
- **Das VPN muss nicht immer an sein.** Pelmut arbeitet ohne Verbindung normal weiter und holt den Abgleich nach. Aktuell ist die Liste
  unterwegs aber nur, solange es verbunden ist.

**Gut zu wissen bei C, D und E (aus dem Internet erreichbar)**

- **Jeder kann den Server ansprechen.** Behalte deshalb das erzeugte Passwort, es ist lang genug, und halte Server und System aktuell.
- **Deine Listen bleiben verschlüsselt.** Wer dazwischen sitzt, sieht aber, wann welche IP-Adresse wie viel überträgt. Bei C ist das
  Cloudflare, dort endet auch die https-Verbindung. Bei D reicht Tailscale die Verbindung nur verschlüsselt durch.

**Gut zu wissen bei A und D (Tailscale)**

- Tailscale ist ein fremder Dienst und vermittelt die Verbindung. Der kostenlose Tarif ist für private Zwecke gedacht, die Grenzen stehen
  in den [Preisen](https://tailscale.com/pricing). Wer für A auch die Vermittlung selbst betreiben will, findet mit Headscale eine freie Alternative.
- **Mit https wird der Rechnername öffentlich sichtbar**, weil jedes Zertifikat in einem öffentlichen Verzeichnis steht
  ([Hintergrund](https://tailscale.com/docs/how-to/set-up-https-certificates)). Bei A wird der Rechner dadurch nicht erreichbar.
  Gib ihm trotzdem keinen verräterischen Namen.

## 3. Server installieren

### Mit Docker

**Docker vorbereiten.** Du brauchst Docker und das Zusatzpaket Compose, mindestens Version 2.24. Prüfen:

```bash
sudo docker compose version
```

Zeigt der Befehl eine passende Nummer, geht es beim nächsten Absatz weiter. Sonst fehlt noch etwas:

- **Fedora:** `sudo dnf install moby-engine docker-compose`
- **Debian, Ubuntu, Raspberry Pi OS und andere:** nach der [Anleitung von Docker](https://docs.docker.com/engine/install/), sie bringt Compose gleich mit
- **NAS:** die Docker- oder Container-App des Herstellers

Danach Docker einmal starten, auch für jeden Neustart: `sudo systemctl enable --now docker`

Je nach System gehört vor jeden `docker`-Befehl in dieser Anleitung ein `sudo`. Das merkst du an der Meldung „permission denied“.

**Fertiges Paket:** `pelmut-server-<Version>.tar.gz` von der [Release-Seite](https://github.com/Mobilai/pelmut-server/releases/latest) laden, auf den Server kopieren und dort

```bash
tar xzf pelmut-server-*.tar.gz
cd pelmut-server-*/
```

**Oder aus dem Quelltext:** `git clone https://github.com/Mobilai/pelmut-server.git && cd pelmut-server`. Der erste Bau dauert einige Minuten und braucht etwa 2 GB Arbeitsspeicher.

Danach in beiden Fällen:

```bash
cp .env.example .env
nano .env                          # PELMUT_URL kannst du noch lassen, sie kommt in Abschnitt 4
docker compose up -d --build
docker compose ps                  # nach etwa einer Minute steht hier „healthy“
curl http://127.0.0.1:47480/v1/health; echo
```

Der letzte Befehl muss eine Zeile mit `pelmut-server` und der Versionsnummer zeigen. Dann läuft der Server.

Der Port 47480 ist danach nur auf dem Server selbst offen. Freigegeben wird er im nächsten Abschnitt.

### Ohne Docker

```bash
java -version                                    # muss 21 oder neuer sein (17 geht auch)
sudo install -D pelmut-server.jar /opt/pelmut/pelmut-server.jar
sudo cp pelmut-server.service /etc/systemd/system/
sudo nano /etc/systemd/system/pelmut-server.service   # PELMUT_URL eintragen
sudo systemctl daemon-reload
sudo systemctl enable --now pelmut-server
systemctl status pelmut-server
```

So lauscht der Server auf allen Adressen des Rechners. Eine Firewall sollte Port 47480 auf das Heimnetz oder VPN beschränken.

### Proxmox

Am einfachsten kommt Pelmut als weiterer Compose-Dienst in den Container oder die VM, in der schon Docker läuft. Der Bedarf ist so
gering, dass ein eigener Container nicht nötig ist. Wer trotzdem einen will: Debian-LXC mit 512 MB und dem Weg „Ohne Docker“.

Tailscale muss in demselben Container laufen wie Pelmut, sonst kann `tailscale serve` nicht dorthin weiterleiten. Ein unprivilegierter
Container braucht dafür das Gerät `/dev/net/tun`: in Proxmox unter Resources → Add → Device Passthrough eintragen und den Container neu
starten ([Anleitung](https://tailscale.com/docs/features/containers/lxc/lxc-unprivileged)).

## 4. Zugang einrichten

### A: Tailscale

1. Konto anlegen und Tailscale auf dem Server und auf jedem Gerät installieren und anmelden ([Download](https://tailscale.com/download)).
2. In der [Verwaltung](https://login.tailscale.com/admin/machines) beim Server **Disable key expiry** wählen. Sonst läuft seine
   Anmeldung nach einigen Monaten ab, und der Abgleich bricht scheinbar grundlos ab. Bei den Handys kannst du es genauso machen.
3. Unter **DNS** MagicDNS und HTTPS Certificates einschalten.
4. Auf dem Server die Freigabe starten. Sie übersteht auch Neustarts:

   ```bash
   sudo tailscale serve --bg 47480
   ```

   Der Befehl zeigt die Adresse, zum Beispiel `https://server.mein-netz.ts.net`. Sie ist nur in deinem Tailscale-Netz erreichbar.
5. Diese Adresse als `PELMUT_URL` in die `.env` schreiben (`nano .env`, das `#` vor der Zeile entfernen) und `docker compose up -d` wiederholen.
   `server.mein-netz` in dieser Anleitung ist nur ein Beispiel, deine Adresse sieht anders aus.

Läuft auf dem Rechner schon ein anderer Dienst über `tailscale serve`, hänge Pelmut an einen eigenen Port:
`sudo tailscale serve --bg --https=47443 47480`. Die Adresse lautet dann `https://server.mein-netz.ts.net:47443`. Das gilt auch, wenn auf
dem Rechner schon Caddy, nginx oder Nextcloud die Ports 443 oder 8443 belegen. `sudo ss -ltnp` zeigt, was vergeben ist.

**Ohne https:** `PELMUT_BIND` auf die Tailscale-Adresse des Servers setzen (`tailscale ip -4`) und als Adresse
`http://100.x.y.z:47480` verwenden. Auch so ist alles verschlüsselt, einmal durch Tailscale und einmal durch Pelmut.
Nachteil: Startet Docker vor Tailscale, gibt es die Adresse noch nicht, und der Container startet erst beim nächsten Versuch.

### B: WireGuard

1. WireGuard auf dem Router oder Server einrichten und für jedes Gerät einen Zugang anlegen. Bei der FRITZ!Box geht das unter
   Internet → Freigaben → VPN (WireGuard). Der Internetanschluss braucht dafür eine von außen erreichbare Adresse.
2. `PELMUT_BIND=0.0.0.0` setzen, damit der Server im Heimnetz antwortet.
3. `PELMUT_URL=http://192.168.x.y:47480` mit der festen Heimnetz-Adresse des Servers eintragen, dann `docker compose up -d`.

### C: Cloudflare Tunnel

Der Server baut selbst eine Verbindung zu Cloudflare auf. Am Router änderst du nichts. Du brauchst ein kostenloses Konto bei
Cloudflare und eine Domain, die dort eingerichtet ist ([Anleitung](https://developers.cloudflare.com/tunnel/get-started/)).

1. Im [Cloudflare-Dashboard](https://dash.cloudflare.com/) unter **Networking → Tunnels** auf **Create Tunnel** gehen und einen Namen vergeben.
2. Das System deines Servers wählen und die angezeigten Befehle auf dem Server ausführen. Die lange Zeichenfolge darin ist der Schlüssel
   zum Tunnel. Behandle sie wie ein Passwort.
3. Unter **Routes** auf **Add route → Published application** gehen. Subdomain zum Beispiel `einkauf`, deine Domain auswählen und als
   **Service URL** `http://localhost:47480` eintragen.
4. `PELMUT_URL=https://einkauf.deine-domain.de` in die `.env` schreiben und `docker compose up -d` ausführen. `PELMUT_BIND` bleibt, wie es ist.

Schalte für diese Adresse **kein** Cloudflare Access und keine Prüfung auf Menschen ein. Pelmut ist kein Browser und käme daran nicht vorbei.
`cloudflared` muss auf demselben Rechner laufen wie Pelmut, und zwar direkt, nicht in einem eigenen Container. Sonst meint `localhost` dort etwas anderes.

### D: Tailscale Funnel

Wie A, nur ist die Adresse aus dem ganzen Internet erreichbar. Tailscale braucht dann nur der Server.

1. Schritte 1 bis 3 von Weg A, aber nur für den Server.
2. Auf dem Server:

   ```bash
   sudo tailscale funnel --bg 47480
   ```

   Beim ersten Mal zeigt der Befehl vielleicht einen Link, unter dem du Funnel erlaubst. Mit `--bg` übersteht die Freigabe auch Neustarts.
3. Die angezeigte Adresse, zum Beispiel `https://server.mein-netz.ts.net`, als `PELMUT_URL` eintragen und `docker compose up -d` ausführen.
   Bis sie überall bekannt ist, können zehn Minuten vergehen.

Erlaubt sind nur die Ports 443, 8443 und 10000. Ist 443 belegt: `sudo tailscale funnel --bg --https=8443 47480`, die Adresse endet dann auf
`:8443`. Auf demselben Port geht entweder `serve` (Weg A) oder `funnel`, der letzte Befehl gewinnt. `sudo tailscale funnel status` zeigt, was
gerade offen ist, `sudo tailscale funnel --https=443 off` schließt es. Mehr dazu [bei Tailscale](https://tailscale.com/docs/features/tailscale-funnel).

### E: Eigene https-Adresse

Nur mit https, unverschlüsselte öffentliche Adressen lehnt Pelmut ab. Beispiel für Caddy, der sich selbst um das Zertifikat kümmert:

```
pelmut.example.org {
    reverse_proxy 127.0.0.1:47480
}
```

Der Dienst davor muss Antworten mindestens 60 Sekunden offen lassen (bei nginx `proxy_read_timeout 60s;`) und Uploads bis 16 MB
erlauben (`client_max_body_size 16m;`). Danach `PELMUT_URL=https://pelmut.example.org` eintragen und `docker compose up -d` ausführen.

### F: Nur Heimnetz

Wie B, aber ohne VPN. Unterwegs meldet Pelmut „Server nicht erreichbar“, das ist dann normal.

### Zugang prüfen

Öffne auf dem Handy im Browser deine Adresse mit `/v1/health` am Ende, am besten mit mobilen Daten statt WLAN (bei F im WLAN).
Erscheint die Zeile mit `pelmut-server`, steht der Zugang. Erst dann lohnt sich der nächste Schritt.

## 5. App verbinden

1. Auf dem Server Adresse, Passwort und QR-Code anzeigen:

   ```bash
   docker compose exec pelmut pelmut-server code
   ```

   Ohne Docker:

   ```bash
   sudo env PELMUT_DATA=/var/lib/pelmut PELMUT_URL=https://… java -jar /opt/pelmut/pelmut-server.jar code
   ```

2. In Pelmut **auf einem Gerät**: Einstellungen → Daten und Abgleich → Server → Eigener Server. QR-Code scannen oder Adresse und Passwort eintippen.
3. Alle weiteren Geräte wie gewohnt koppeln: Haushalt beitreten und den QR-Code des ersten Geräts scannen. Er enthält den Serverzugang.
   Schon gekoppelte Geräte übernehmen ihn von selbst, sobald sie einmal im selben WLAN sind.

Der QR-Code des Servers und die Einladung enthalten Zugangsdaten. Zeig sie nur Leuten, denen du vertraust.

Der Abgleich läuft bei geöffneter App binnen Sekunden, im Hintergrund etwa alle 30 Minuten. Den genauen Zeitpunkt bestimmt Android.

### Weitere Personen

Bei C, D und E genügt die Einladung in den Haushalt. Bei A und B braucht jede Person zusätzlich den Zugang zum VPN. Bei Tailscale gibt es dafür zwei Wege
([Vergleich](https://tailscale.com/docs/reference/inviting-vs-sharing)):

- **Nur diesen Rechner teilen** (Share in der Verwaltung). Die Person nutzt ihr eigenes Tailscale-Konto und sieht nur diesen einen
  Rechner, allerdings alle Dienste darauf.
- **Ins eigene Netz einladen.** Passt für den eigenen Haushalt. Die Person kann standardmäßig alle Geräte im Netz erreichen.

## 6. Betrieb

**Aktualisieren.** Nicht bei jeder neuen App nötig: Alle Server 1.x arbeiten mit allen neueren Apps. Braucht eine Funktion einen neueren Server,
sagt Pelmut es dir. Was neu ist, steht in der Datei `CHANGELOG.md`. Neues Paket entpacken, die alte `.env` hineinkopieren und den Startbefehl aus Abschnitt 3 noch einmal ausführen. Stammt die `.env` aus der Zeit vor 1.3.0, fehlt darin die Zeile `COMPOSE_FILE=…` aus der neuen `.env.example`. Trage sie nach, sonst sucht Docker ein fertiges Image. Passwort und Daten liegen im Volume und bleiben erhalten.

**Sichern.** Nicht nötig. Der Server hält nur Kopien, das Original liegt auf jedem Gerät. Ist er weg, laden die Geräte ihren
Stand von selbst neu hoch. Du musst dann nur Adresse und Passwort wieder eintragen, falls sie sich geändert haben.
Umgekehrt gilt: **Der Server ersetzt keine Sicherung.** Löschst du etwas, verschwindet es auf allen Geräten. Für echte
Sicherungen gibt es in der App unter Einstellungen → Daten und Abgleich → Sichern.

**Passwort ändern.** `PELMUT_PASSWORD` in der `.env` setzen, `docker compose up -d` ausführen und in der App auf einem Gerät
den Server neu einrichten. Geräte, die nicht im selben WLAN sind, brauchen das neue Passwort von Hand. Gastpasswörter
werden aus dem Serverpasswort berechnet und gelten danach ebenfalls nicht mehr.

**Umziehen.** Den neuen Server einrichten, während der alte noch läuft, und auf einem Gerät eintragen. Die anderen erfahren die
neue Adresse über den alten Server. Nach ein paar Tagen kannst du ihn abschalten.

**Partys.** Einfacher ist der Pelmut-Server, er ist auch vorgewählt: Gäste brauchen dort nur die Einladung. Beim Anlegen kannst du
stattdessen „Dein Server“ wählen. Dann gilt:

- Jeder Gast muss deinen Server erreichen. Mit Weg A heißt das, ihn in dein Tailnet einzuladen oder den Server mit ihm zu teilen. Mit
  einer öffentlichen Adresse genügt die Einladung.
- Gäste bekommen ein eigenes Passwort, das nur für diese Party gilt. Dein Serverpasswort erfahren sie nicht.
- Es gilt die Grenze aus `PELMUT_MAX_DEVICES`, also 20 Geräte.
- Auflösen für alle klappt wie sonst. Ohne Auflösen löscht jedes Gerät die Party spätestens eine Woche nach dem Ende und nimmt dabei
  seinen Stand vom Server.

**Abschalten.** In Pelmut wieder den Pelmut-Server oder „Nur im selben WLAN“ wählen. Danach auf dem Server `docker compose down -v`,
das löscht auch die abgelegten Kopien und das Passwort. Die Listen auf den Geräten bleiben. Denk auch an Tunnel oder Funnel.

**Mehrere Haushalte** können sich einen Server teilen, etwa Freunde. In Pelmut gibt es dafür unter „Abgleich unterwegs“ den Knopf
„Server teilen“ mit QR-Code und fertiger Nachricht. Die Haushalte sehen voneinander nichts. Wer das Serverpasswort kennt,
könnte aber die abgelegten Stände anderer löschen oder überschreiben, also nur mit Leuten teilen, denen du vertraust.

**SSD schonen.** Der Server sammelt Änderungen bis zu fünf Minuten im Arbeitsspeicher und schreibt dann nur den neuesten Stand. Eure Geräte
merken davon nichts, sie bekommen jede Änderung sofort. Beim Beenden speichert er alles. Fällt der Strom aus, fehlen höchstens die letzten
Minuten, und die Geräte laden sie beim nächsten Abgleich neu hoch.

**Aufräumen.** Meldet sich ein Gerät 180 Tage lang nicht mit Änderungen, entfernt der Server dessen Kopie. Kommt es wieder,
lädt es sie neu hoch.

### Einstellungen

| Variable | Bedeutung | Standard |
| --- | --- | --- |
| `PELMUT_URL` | Adresse für den QR-Code, sonst ohne Wirkung | leer |
| `PELMUT_PASSWORD` | eigenes Serverpasswort, mindestens 12 Zeichen | wird erzeugt |
| `PELMUT_BIND` | nur Compose: Adresse, auf der der Port offen ist | `127.0.0.1` |
| `PELMUT_PORT` | Port des Servers | `47480` |
| `PELMUT_DATA` | Datenordner | `/data`, sonst `data` |
| `PELMUT_MAX_HOUSEHOLDS` | höchste Zahl an Haushalten. `auto`: so viele, wie Platz haben | `20` |
| `PELMUT_MAX_DEVICES` | höchste Zahl an Geräten je Haushalt | `20` |
| `PELMUT_MAX_PARTY_DEVICES` | dasselbe für Party-Haushalte, nur offen | `50` |
| `PELMUT_MAX_MB` | größter erlaubter Datenstand | `16` |
| `PELMUT_KEEP_DAYS` | so lange bleiben Stände stiller Geräte | `180` |
| `PELMUT_MAX_HOUSEHOLD_MB` | Speicher je Haushalt | `320` |
| `PELMUT_MAX_TOTAL_MB` | Speicher für alle zusammen. `auto`: wächst mit der Platte. Ein Fünftel, höchstens 2 GB, bleibt für die Haushalte frei, die schon da sind | `2048` |
| `PELMUT_SAVE_SECONDS` | so lange sammelt der Server Änderungen, bevor er sie schreibt. `0`: sofort | `300` |
| `PELMUT_MAX_WAITING` | gleichzeitig geöffnete Apps | `200`, offen `5000` |
| `PELMUT_OPEN` | `true`: Haushalte melden sich ohne Passwort selbst an. Nur für Server, die für alle gedacht sind | `false` |
| `PELMUT_NEW_PER_DAY` | nur offen: neue Haushalte je Anschluss und Tag | `10` |
| `PELMUT_NEW_PARTIES_PER_DAY` | nur offen: davon höchstens so viele Partys | `3` |
| `PELMUT_PARTY_PERCENT` | nur offen: Anteil an Plätzen und Speicher, den Partys höchstens belegen | `25` |
| `PELMUT_IP_HEADER` | nur offen: Kopfzeile mit der Geräteadresse, bei Cloudflare `CF-Connecting-IP`. Nur setzen, wenn niemand am Dienst davor vorbeikommt | leer |

Alle Variablen gehören in die Datei `.env`, danach `docker compose up -d`. Nur `PELMUT_DATA` und `PELMUT_PORT` sind im Container fest.

### Haushalte ansehen und sperren

`pelmut-server status` zeigt auf einen Blick, wie viele Haushalte es gibt und wie viel Platz noch frei ist.

`pelmut-server haushalte` zeigt je Haushalt Kennung, Geräte, Größe und letzten Zeitpunkt, nie den Inhalt. Auf einem offenen Server
sperrt `pelmut-server sperren <Kennung>` einen Haushalt ohne Neustart und löscht seine Daten innerhalb einer Stunde.
`pelmut-server freigeben <Kennung>` hebt das wieder auf.

## 7. Wenn etwas nicht klappt

Zuerst auf dem Server prüfen: `curl http://127.0.0.1:47480/v1/health` muss eine Zeile mit `pelmut-server` liefern. Danach die Adresse
mit `/v1/health` am Ende im Browser des Handys öffnen. Klappt das Erste, aber nicht das Zweite, liegt es am Zugang und nicht an Pelmut.

| Meldung in Pelmut | Ursache und Abhilfe |
| --- | --- |
| Server nicht erreichbar | VPN aus oder abgemeldet, anderes VPN aktiv, Server oder Tunnel aus, oder `PELMUT_BIND` passt nicht zum gewählten Weg |
| Die Adresse ist nicht auffindbar | Tippfehler, VPN aus oder MagicDNS nicht eingeschaltet |
| Die gesicherte Verbindung klappt nicht | https in der Adresse, obwohl der Server ohne läuft, oder ein selbst erstelltes Zertifikat. Diese werden nicht unterstützt |
| Unter dieser Adresse antwortet kein Pelmut-Server | Falscher Port, ein anderer Dienst auf derselben Adresse oder eine Anmeldeseite davor, etwa Cloudflare Access |
| Der Pelmut-Server antwortet nicht, nur der Dienst davor | Container läuft nicht: `docker compose ps` und `docker compose logs`. Beim Tunnel: Service URL prüfen |
| Die Adresse leitet weiter | Die Adresse eintragen, bei der man am Ende landet, meist mit https statt http |
| Der Server ist voll oder nimmt keine weiteren Geräte auf | Grenzen in Abschnitt 6 erhöhen, etwa `PELMUT_MAX_DEVICES` |
| Das Serverpasswort stimmt nicht | `pelmut-server code` zeigt das gültige |
| Die Uhr … geht falsch | Automatische Uhrzeit einschalten, auf dem Server `timedatectl` prüfen |
| Kein Schreibzugriff (im Protokoll) | Bei eigenem Ordner statt Volume: `sudo chown 10001:10001 <Ordner>` |
| `unknown shorthand flag: 'd' in -d` | Das Zusatzpaket Compose fehlt, siehe Abschnitt 3 |
| `permission denied` oder `Cannot connect to the Docker daemon` | `sudo` vor den Befehl setzen. Hilft das nicht: `sudo systemctl enable --now docker` |
| `port is already allocated` (beim Start) | Port 47480 ist belegt: `sudo ss -ltnp \| grep 47480` zeigt, wovon |
| `docker compose` sucht ein Image und bekommt keinen Zugriff | In der `.env` fehlt die Zeile `COMPOSE_FILE=…` aus der `.env.example` |
| Abgleich nur bei offener App | In den Android-Einstellungen für Pelmut (und die VPN-App) den Akkuverbrauch auf „Nicht eingeschränkt“ stellen |

## 8. Sicherheit und Datenschutz

- Die Daten verschlüsselt jedes Gerät mit dem Haushaltsschlüssel (AES-256-GCM), bevor sie es verlassen. Der Server kennt diesen
  Schlüssel nicht und kann nichts lesen, auch nicht, wenn ihn jemand übernimmt.
- Sichtbar sind für den Server: eine zufällige Kennung je Haushalt und Gerät, die Größe des Stands, Zeitpunkte und die IP-Adresse.
  Ins Protokoll schreibt er davon nichts. Ein offener Server zählt Anmeldungen je IP-Adresse im Arbeitsspeicher, höchstens einen Tag.
- Das Serverpasswort schützt nur davor, dass Fremde den Speicher benutzen. Es wird nie übertragen, die App weist sich mit einer
  Prüfsumme aus. Die Daten selbst schützt der **Kopplungscode**. Wer ihn hat, gehört zum Haushalt.
- Ein verlorenes Handy lässt sich nicht einzeln aussperren. Verlasse in dem Fall mit allen übrigen Geräten den Haushalt, lege einen neuen an
  und ändere das Serverpasswort. Deine Daten bleiben dabei auf den Geräten.
- Der eigene Server ruft niemanden an, weder den Entwickler noch Dritte. Auch neue Versionen sucht er nicht selbst.

## 9. Für Entwickler

Der Server ist ein Briefkasten ohne eigene Logik. Er steht unter der AGPL-3.0 (Datei `LICENSE`).

| Anfrage | Zweck |
| --- | --- |
| `GET /v1/health` | offen, für Überwachung. Nennt Version und Funktionen |
| `GET /v1/households/<h>/devices` | Liste der Stände. Mit `?rev=…&wait=40` wartet sie auf eine Änderung |
| `GET`, `PUT`, `DELETE /v1/households/<h>/devices/<d>` | Stand holen, ablegen, entfernen |
| `DELETE /v1/households/<h>` | alles von diesem Haushalt entfernen. Eine Party mit Kennzeichen löst nur auf, wer im Inhalt das Geheimnis dazu schickt, sonst kommt 403. Danach antwortet jede Anfrage mit 410 und `{"error":"gone","secret":"…"}`, bis acht Tage nach dem Ende |
| `PUT /v1/households/<h>/access` | nur offen: Haushalt mit eigenem Schlüssel (64 Hexzeichen im Inhalt) anmelden, unterschrieben mit diesem Schlüssel. Mit `?until=<Sekunden seit 1970>` (höchstens 215 Tage voraus, sonst kommt 400) ein Haushalt auf Zeit: mehr Geräte, die Stände sind einen Tag nach dem Ende gelöscht. Mit `&owner=<64 Hexzeichen>` dazu das Kennzeichen dessen, der die Party angelegt hat: `SHA-256("pelmut-party-owner-v1:" + Geheimnis)`. Beides zählt nur bei der ersten Anmeldung |

Jede Anfrage außer `health` trägt `X-Pelmut-Time` (Sekunden seit 1970), `X-Pelmut-Hash` (SHA-256 des Inhalts) und `X-Pelmut-Auth`:
HMAC-SHA256 über Methode, Pfad samt Suchteil, Zeit und Hash, getrennt durch Zeilenumbrüche. Schlüssel ist
`SHA-256("pelmut-server-v1:" + Passwort)`. Für einen einzelnen Haushalt gilt
auch dessen Gastpasswort: `"gast-"` und die ersten 32 Zeichen von `HMAC-SHA256(SHA-256("pelmut-server-guest-v1:" + Passwort), Haushalt)` in Hex. Pfade beginnen immer bei `/v1`, auch wenn davor ein Unterordner liegt.

Jede Antwort nennt ab 1.3.0 in `X-Pelmut-Server` die Version und in `X-Pelmut-Features`, was der Server kann, durch Leerzeichen getrennt:

| Name | Bedeutung |
| --- | --- |
| `guests` | Gäste bekommen ein eigenes Passwort für ihren Haushalt |
| `dissolve` | Partys lassen sich für alle auflösen |
| `party-devices` | mehr Geräte in Party-Haushalten |
| `open` | Haushalte melden sich ohne Passwort selbst an |
| `party-dates` | Partys lassen sich bis zu sechs Monate im Voraus anlegen |

Eine App soll nach dem Namen fragen, nicht nach der Version. Fehlt einer, läuft der Abgleich ohne diese Funktion weiter. Namen werden nie geändert.

### Selbst bauen

Der Ordner braucht nichts von außerhalb, nur Java 21 oder Docker:

```bash
./gradlew test serverJar           # build/dist/pelmut-server.jar
docker build -t pelmut-server .    # läuft auf x86 und auf ARM mit 64 Bit, etwa einem Raspberry Pi
```
