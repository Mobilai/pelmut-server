package app.pelmut.server

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.system.exitProcess

private val version = object {}.javaClass.`package`.implementationVersion ?: "dev"

private fun env(name: String) = System.getenv(name)?.trim()?.ifEmpty { null }

private fun number(name: String, default: Int, range: IntRange): Int {
    val text = env(name) ?: return default
    return text.toIntOrNull()?.takeIf { it in range } ?: fail("$name muss eine Zahl von ${range.first} bis ${range.last} sein, nicht „$text“")
}

/** Wie [number], „auto“ heißt: Der Server richtet sich nach dem Platz auf der Platte. */
private fun numberOrAuto(name: String, default: Int, range: IntRange): Int = if (env(name) == "auto") Store.AUTO else number(name, default, range)

private fun fail(message: String): Nothing {
    System.err.println("Pelmut-Server: $message")
    exitProcess(1)
}

private fun log(message: String) = println("${LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)} $message")

fun main(args: Array<String>) {
    // In schlanken Containern ist oft keine Sprache gesetzt. Dann würden Umlaute und der QR-Code zu Fragezeichen.
    System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8))
    System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8))
    val data = File(env("PELMUT_DATA") ?: "data")
    val port = number("PELMUT_PORT", PelmutServer.DEFAULT_PORT, 1..65535)
    when (args.firstOrNull()) {
        null -> serve(data, port)
        "code" -> showCode(data)
        "health" -> exitProcess(if (healthy(port)) 0 else 1)
        "haushalte" -> households(data)
        "status" -> status(data)
        "sperren" -> block(data, args.getOrNull(1), true)
        "freigeben" -> block(data, args.getOrNull(1), false)
        else -> fail("Unbekannter Befehl „${args[0]}“. Es gibt: code, status, health, haushalte, sperren, freigeben, oder ohne Angabe den Server starten")
    }
}

private fun serve(data: File, port: Int) {
    // Schutz gegen Verbindungen, die absichtlich langsam senden. Muss vor dem ersten HttpServer gesetzt sein.
    System.setProperty("sun.net.httpserver.maxReqTime", "60")
    // Und gegen solche, die ihre Antwort nie abholen. Die Zeit zählt ab der Anfrage, also samt den bis zu 50 Sekunden Warten auf eine Änderung.
    System.setProperty("sun.net.httpserver.maxRspTime", "240")
    // Beim Lesen und Senden hält der HTTP-Server von Java 21 auch leichte Threads fest (behoben ab Java 24). Von Haus aus gibt es dafür nur so viele
    // Träger wie Prozessorkerne: Zwei Handys mit schlechtem Netz brächten einen kleinen Server für alle zum Stehen. Angelegt werden sie erst bei Bedarf.
    for (k in listOf("parallelism", "maxPoolSize")) System.setProperty("jdk.virtualThreadScheduler.$k", "$CARRIERS")
    val password = password(data)
    val saveSeconds = number("PELMUT_SAVE_SECONDS", 300, 0..3600)
    val store = try {
        Store(File(data, "households"), numberOrAuto("PELMUT_MAX_HOUSEHOLDS", 20, 1..100_000), number("PELMUT_MAX_DEVICES", 20, 1..1000),
            maxTotal = numberOrAuto("PELMUT_MAX_TOTAL_MB", 2048, 1..10_000_000) * MB, maxPerHousehold = number("PELMUT_MAX_HOUSEHOLD_MB", 320, 1..100_000) * MB, maxPartyDevices = number("PELMUT_MAX_PARTY_DEVICES", 50, 1..1000),
            partyShare = number("PELMUT_PARTY_PERCENT", 25, 1..100) / 100.0, saveAfterMs = saveSeconds * 1000L, log = ::log)
    } catch (e: IllegalStateException) {
        fail("${e.message}. Gehört der Datenordner dem Benutzer, unter dem der Server läuft?")
    }
    val open = when (env("PELMUT_OPEN")) { null, "false" -> false; "true" -> true; else -> fail("PELMUT_OPEN muss true oder false sein") }
    val guard = if (open) Guard(env("PELMUT_IP_HEADER"), number("PELMUT_NEW_PER_DAY", 10, 1..100_000), number("PELMUT_NEW_PARTIES_PER_DAY", 3, 1..100_000), blockedFile = blocked(data)) else null
    val keepDays = number("PELMUT_KEEP_DAYS", 180, 7..3650)
    val aloneDays = number("PELMUT_KEEP_ALONE_DAYS", 30, 7..3650)
    val invites = Invites(File(data, "invites"), store)
    val server = try {
        PelmutServer(store, Auth(password), port, version, number("PELMUT_MAX_MB", 16, 1..64) * 1024 * 1024, ::log, guard, number("PELMUT_MAX_WAITING", if (open) 5000 else 200, 1..100_000), invites)
    } catch (e: java.net.BindException) {
        fail("Port $port ist schon belegt")
    }
    Runtime.getRuntime().addShutdownHook(Thread { server.stop(); store.flush() })
    // Ein Fehler, etwa eine volle Platte, darf diese Läufe nicht beenden. Sonst speicherte und räumte bis zum Neustart niemand mehr auf.
    if (saveSeconds > 0) Thread { while (true) { Thread.sleep(saveSeconds * 1000L); keepGoing("Speichern") { store.flush() } } }.apply { isDaemon = true }.start()
    var warned = 0L
    Thread {
        while (true) {
            keepGoing("Aufräumen") {
                val n = store.prune(keepDays * 86_400_000L, guard?.blocked().orEmpty(), aloneDays * 86_400_000L)
                invites.prune()
                if (n > 0) log("$n lange stille Geräte entfernt")
                tight(data)?.let { if (System.currentTimeMillis() - warned > 86_400_000L) { warned = System.currentTimeMillis(); log(it) } }
            }
            Thread.sleep(3_600_000L)
        }
    }.apply { isDaemon = true }.start()
    server.start()
    val (households, devices) = store.summary()
    log("Pelmut-Server $version läuft auf Port $port ($households Haushalte, $devices Geräte)")
    if (open) log("Haushalte dürfen sich selbst anmelden")
    log("Zum Verbinden der App: Befehl „pelmut-server code“ im Container ausführen (ohne Docker: java -jar pelmut-server.jar code)")
}

private fun keepGoing(what: String, run: () -> Unit) { try { run() } catch (e: Throwable) { log("$what hat nicht geklappt, nächster Versuch folgt: ${e::class.simpleName}") } }

private const val MB = 1024L * 1024
private const val CARRIERS = 128

private fun blocked(data: File) = File(data, "blocked")

/** Was der Betreiber sehen kann, um Missbrauch zu erkennen: nur Kennungen, Größe und Zeitpunkt. */
private fun households(data: File) {
    val off = Guard.readBlocked(blocked(data))
    val all = File(data, "households").listFiles { f -> f.isDirectory && Store.HOUSEHOLD.matches(f.name) }.orEmpty()
        .map { d -> d to d.listFiles { f -> f.name.endsWith(".bin") }.orEmpty() }.sortedByDescending { (_, f) -> f.sumOf { it.length() } }
    println("${all.size} Haushalte, ${all.sumOf { it.second.sumOf { f -> f.length() } } / 1024} kB")
    println("Kennung       Geräte       kB  zuletzt")
    for ((d, f) in all) {
        val last = f.maxOfOrNull { it.lastModified() }?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() } ?: "-"
        println("%s %7d %8d  %s%s".format(d.name, f.size, f.sumOf { it.length() } / 1024, last, if (d.name in off) "  gesperrt" else ""))
    }
}

/** Warnung, bevor der Platz knapp wird. */
private fun tight(data: File): String? {
    val d = Store.Disk(data.usableSpace, data.totalSpace)
    return when {
        d.size <= 0 -> null
        d.free < d.keepFree -> "Die Platte ist voll. Mit „auto“ nimmt der Server keine größeren Stände mehr an, bitte vergrößern"
        d.free < d.keepForOld -> "Nur noch ${d.free / MB} MB frei. Mit „auto“ nimmt der Server keine neuen Haushalte mehr auf, bitte vergrößern"
        d.free < d.keepForOld * 3 / 2 -> "Der Platz wird knapp: ${d.free / MB} MB frei. Unter ${d.keepForOld / MB} MB nimmt der Server mit „auto“ keine neuen Haushalte mehr auf"
        else -> null
    }
}

/** Auf einen Blick: Läuft er, wie voll ist er? */
private fun status(data: File) {
    val all = File(data, "households").listFiles { f -> f.isDirectory && Store.HOUSEHOLD.matches(f.name) }.orEmpty()
    val states = all.flatMap { d -> d.listFiles { f -> f.name.endsWith(".bin") }.orEmpty().toList() }
    println("Fassung:   $version, ${if (healthy(number("PELMUT_PORT", PelmutServer.DEFAULT_PORT, 1..65535))) "läuft" else "antwortet nicht"}")
    println("Haushalte: ${all.size}, davon ${all.count { File(it, "until").exists() }} Partys und ${states.groupBy { it.parentFile }.count { it.value.size == 1 }} mit nur einem Gerät")
    println("Geräte:    ${states.size}")
    println("Belegt:    ${states.sumOf { it.length() } / 1024} kB")
    println("Platte:    ${data.usableSpace / MB} von ${data.totalSpace / MB} MB frei")
    println(tight(data) ?: "Es ist genug Platz.")
    println("Neues steht hier nach einigen Minuten, so lange sammelt der Server.")
}

private fun block(data: File, id: String?, on: Boolean) {
    if (id == null || !Store.HOUSEHOLD.matches(id)) fail("Bitte die Kennung angeben, wie „pelmut-server haushalte“ sie zeigt")
    val file = blocked(data)
    val next = Guard.readBlocked(file).let { if (on) it + id else it - id }
    val fresh = File(data, "blocked.tmp").apply { writeText(next.sorted().joinToString("") { "$it\n" }) }
    // Der Server läuft unter einem eigenen Benutzer und muss die Datei lesen können. Sie enthält nichts Geheimes.
    fresh.setReadable(true, false)
    Files.move(fresh.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    println(if (on) "$id ist gesperrt. Seine Daten entfernt der Server innerhalb einer Stunde." else "$id darf wieder")
}

/** Aus der Umgebung oder beim ersten Start erzeugt und im Datenordner abgelegt. */
private fun password(data: File): String {
    env("PELMUT_PASSWORD")?.let { p ->
        if (p.length < 12) fail("PELMUT_PASSWORD braucht mindestens 12 Zeichen")
        return p
    }
    val file = File(data, "password")
    if (file.exists()) return file.readText().trim().ifEmpty { fail("$file ist leer") }
    val alphabet = "abcdefghjkmnpqrstuvwxyz23456789" // ohne i, l, o, 0, 1
    val random = SecureRandom()
    val fresh = (1..5).joinToString("-") { (1..5).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("") }
    try {
        data.mkdirs()
        file.writeText(fresh + "\n")
        runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
    } catch (e: java.io.IOException) {
        fail("Kein Schreibzugriff auf $data. Gehört der Ordner dem Benutzer, unter dem der Server läuft?")
    }
    log("Neues Serverpasswort erzeugt")
    return fresh
}

private fun showCode(data: File) {
    val url = env("PELMUT_URL")
    if (env("PELMUT_PASSWORD") == null && !File(data, "password").exists()) fail("Noch kein Passwort vorhanden. Bitte zuerst den Server starten")
    val password = password(data)
    println("Adresse:  ${url ?: "die Adresse, unter der du diesen Server erreichst"}")
    println("Passwort: $password")
    if (url == null) {
        println("\nMit PELMUT_URL (z. B. https://server.mein-netz.ts.net) steht hier auch ein QR-Code zum Scannen.")
        return
    }
    println("\nIn Pelmut: Einstellungen → Daten und Abgleich → Server → Eigener Server → QR-Code scannen\n")
    println(qr("pelmut-server\n$url\n$password"))
    println("\nOder diesen Link auf dem Handy öffnen (ab App 0.26.3). Er enthält das Passwort, gib ihn nur an Leute weiter, denen du vertraust:\n")
    println("https://pelmut.app/verbinden#" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("$url\n$password".toByteArray()))
}

/** QR-Code aus halben Blöcken, damit er im Terminal quadratisch bleibt. Hell auf dunklem Grund umgekehrt gezeichnet. */
private fun qr(text: String): String {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    return (0 until m.height step 2).joinToString("\n") { y ->
        (0 until m.width).joinToString("") { x ->
            val top = !m.get(x, y)
            val bottom = y + 1 >= m.height || !m.get(x, y + 1)
            if (top && bottom) "█" else if (top) "▀" else if (bottom) "▄" else " "
        }
    }
}

private fun healthy(port: Int): Boolean = runCatching {
    val c = URI("http://127.0.0.1:$port/v1/health").toURL().openConnection() as HttpURLConnection
    c.connectTimeout = 3000
    c.readTimeout = 3000
    c.responseCode == 200
}.getOrDefault(false)
