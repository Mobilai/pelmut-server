# Pelmut-Server

Der Sync-Server für [Pelmut](https://pelmut.app), die Einkaufsliste mit Vorratskammer. Er bewahrt für jedes Gerät eine verschlüsselte Kopie auf,
damit der Abgleich auch unterwegs klappt. Lesen kann er sie nicht.

> **Du brauchst ihn nicht, um Pelmut zu benutzen.** Pelmut bringt seinen Sync-Server frei Haus mit. Dieses Projekt ist für alle, die lieber selbst hosten.

- **Nur für den Abgleich.** Er ist keine Sicherung und keine Webseite, auf der du deine Listen siehst. Pelmut funktioniert auch ohne ihn.
- **Partys laufen von sich aus über den Pelmut-Server,** weil Gäste dort nur die Einladung brauchen. Wer möchte, wählt beim Anlegen
  den eigenen.
- **Klein.** Ein Programm ohne Datenbank, 256 MB Arbeitsspeicher genügen. Läuft auf x86 und auf ARM mit 64 Bit, etwa einem Raspberry Pi.

Kurz erklärt auf der Webseite: [einrichten](https://pelmut.app/installieren#server) und [was der Server sieht](https://pelmut.app/server).

## In fünf Minuten ausprobieren

Du brauchst Docker mit Compose ab Version 2.24 ([so bekommst du es](docs/SELBST-HOSTEN.md#3-server-installieren)). In diesem Ordner, je nach System mit `sudo` vor `docker`:

```bash
cp .env.example .env
docker compose up -d --build
curl http://127.0.0.1:47480/v1/health; echo
```

Der letzte Befehl zeigt eine Zeile mit `pelmut-server`, sobald der Server läuft. Er ist dann nur auf diesem Rechner erreichbar.

**Damit deine Geräte ihn erreichen,** wählst du einen Zugang: Tailscale, WireGuard, Cloudflare Tunnel, Tailscale Funnel, eine eigene https-Adresse oder nur
das Heimnetz. Welcher passt und wie es geht, steht Schritt für Schritt in der **[Anleitung](docs/SELBST-HOSTEN.md)**.

## Wo steht was?

| Frage | Antwort |
| --- | --- |
| Was brauche ich, und welcher Zugang passt? | [Abschnitte 1 und 2](docs/SELBST-HOSTEN.md#1-was-du-brauchst) |
| Wie installiere ich ihn, auch ohne Docker? | [Abschnitt 3](docs/SELBST-HOSTEN.md#3-server-installieren) |
| Wie verbinde ich die App? | [Abschnitt 5](docs/SELBST-HOSTEN.md#5-app-verbinden) |
| Aktualisieren, umziehen, Einstellungen | [Abschnitt 6](docs/SELBST-HOSTEN.md#6-betrieb) |
| Es klappt nicht | [Abschnitt 7](docs/SELBST-HOSTEN.md#7-wenn-etwas-nicht-klappt) |
| Was kann der Server sehen? | [Abschnitt 8](docs/SELBST-HOSTEN.md#8-sicherheit-und-datenschutz) |
| Was ist neu? | [CHANGELOG.md](CHANGELOG.md) |

Fragen und Fehler gern als Issue oder an kontakt@pelmut.app. Fremden Code nehme ich vorerst nicht auf, Hinweise sehr gern. Schick dabei nie das Serverpasswort, den QR-Code oder eine Einladung mit.

## Lizenz

[AGPL-3.0](LICENSE), gültig für alles in diesem Projekt. Du darfst den Server nutzen, ändern und weitergeben. Bietest du anderen eine geänderte
Fassung an, bekommen sie auch deren Quelltext.

Der Name „Pelmut“ und das Maskottchen gehören nicht dazu. Gib einer eigenen Fassung bitte einen eigenen Namen.
