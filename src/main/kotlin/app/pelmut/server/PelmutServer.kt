package app.pelmut.server

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Der Server ist ein Briefkasten: Jedes Gerät legt seinen verschlüsselten Datenstand ab und holt die der anderen.
 * Zusammengeführt wird auf den Geräten, der Server kann nichts davon lesen.
 *
 *   GET    /v1/health                                offen, für Docker und Überwachung
 *   GET    /v1/households/<h>/devices[?rev=&wait=]   Liste, wartet auf Wunsch auf eine Änderung
 *   GET    /v1/households/<h>/devices/<d>            Datenstand holen
 *   PUT    /v1/households/<h>/devices/<d>            Datenstand ablegen
 *   DELETE /v1/households/<h>/devices/<d>            eigenen Datenstand entfernen
 *   PUT    /v1/households/<h>/access                 Haushalt mit eigenem Schlüssel anmelden, nur mit [guard]
 *          ?until=<Sekunden>                       Haushalt auf Zeit: mehr Geräte, danach löscht ihn der Server
 *          &owner=<64 Hexzeichen>                  Kennzeichen dessen, der die Party angelegt hat
 *   PUT    /v1/households/<h>/invites/<nummer>?until=<Sekunden>   Einladung ablegen, verschlüsselt, höchstens sieben Tage oder bis
 *                                                    zum Ende der Party
 *   DELETE /v1/households/<h>/invites[/<nummer>]     zurückziehen, ohne Nummer alle
 *   GET    /v1/invites/<nummer>                      abholen, ohne Anmeldung: Wer eingeladen ist, kennt den Haushalt ja noch nicht
 *   DELETE /v1/households/<h>                        alles von diesem Haushalt entfernen. Eine Party mit Kennzeichen löst nur
 *                                                    auf, wer im Inhalt das Geheimnis dazu schickt. Danach antwortet jede
 *                                                    Anfrage mit 410 und diesem Geheimnis, damit alle Geräte es prüfen können
 */
class PelmutServer(
    private val store: Store,
    private val auth: Auth,
    port: Int,
    private val version: String,
    private val maxBytes: Int,
    private val log: (String) -> Unit = {},
    /** Gesetzt = Haushalte dürfen sich selbst anmelden. */
    private val guard: Guard? = null,
    maxWaiting: Int = 200,
    private val invites: Invites? = null,
) {
    private val http = HttpServer.create(InetSocketAddress(port), 0)
    /** Ab Java 21 leichte Threads: Jede geöffnete App hält eine Anfrage offen, und das können Tausende sein. */
    private val pool: ExecutorService = runCatching { Executors::class.java.getMethod("newVirtualThreadPerTaskExecutor").invoke(null) as ExecutorService }
        .getOrElse { Executors.newCachedThreadPool { r -> Thread(r, "pelmut-http").apply { isDaemon = true } } }
    /** Begrenzt, wie viele Anfragen zugleich rechnen. Wer auf ein langsames Gerät wartet, gibt seinen Platz so lange ab, siehe [aside]. */
    private val slots = Semaphore(MAX_PARALLEL)
    /** So viele Anfragen darf ein Haushalt zugleich offen haben. Sonst könnte ein einzelner alle anderen aussperren. */
    private val shares = java.util.concurrent.ConcurrentHashMap<String, Semaphore>()
    /** Speicher für Stände, die gerade ankommen, in Blöcken von [CHUNK]. Gezählt wird, was wirklich da ist, nicht was angekündigt wurde. */
    private val memory = Semaphore((Runtime.getRuntime().maxMemory() / 8 / CHUNK).toInt())
    /** Sehr große kommen nacheinander dran. Sonst hielte jeder ein Stück vom Speicher fest, und keiner würde fertig. */
    private val large = Semaphore(maxOf(1, (Runtime.getRuntime().maxMemory() / 8 / maxBytes).toInt()))
    /** Wer auf Änderungen wartet, belegt kaum etwas und zählt deshalb getrennt. */
    private val waiting = Semaphore(maxWaiting)
    private var lastDenied = 0L
    private var lastLimit = 0L
    private var lastOften = 0L
    /** Was dieser Server kann. Die App fragt danach und nicht nach der Nummer. Neues hinten anfügen, nie etwas umbenennen. */
    private val features = listOfNotNull("guests", "dissolve", "party-devices", "open".takeIf { guard != null }, "party-dates".takeIf { guard != null }, "invites".takeIf { invites != null })

    val port: Int get() = http.address.port

    init {
        http.executor = pool
        http.createContext("/") { ex ->
            if (!slots.tryAcquire(2, TimeUnit.SECONDS)) {
                runCatching { reply(ex, 503, error("busy")) }
            } else {
                try {
                    handle(ex)
                } catch (e: GoneException) {
                    runCatching { reply(ex, 410, e.secret?.let { """{"error":"gone","secret":"$it"}""" } ?: error("gone")) }
                } catch (e: VanishedException) {
                    runCatching { reply(ex, 401, error("password")) }
                } catch (e: LimitException) {
                    runCatching { reply(ex, 507, error("limit")) }
                    val t = System.currentTimeMillis()
                    if (t - lastLimit > 60_000) { lastLimit = t; log("Abgelehnt: ${e.message}") }
                } catch (e: BusyException) {
                    runCatching { reply(ex, 503, error("busy")) }
                } catch (e: OutOfMemoryError) {
                    runCatching { reply(ex, 503, error("busy")) }
                    log("Zu wenig Arbeitsspeicher für eine Anfrage")
                } catch (e: java.io.IOException) {
                    // Gegenstelle weg oder Platte voll. Nur Letzteres ist unser Problem.
                    if (e.message?.contains("space", ignoreCase = true) == true) log("Kein Speicherplatz mehr")
                    runCatching { reply(ex, 500, error("storage")) }
                } catch (e: InterruptedException) {
                    // Server fährt herunter, während ein Gerät auf Änderungen wartet.
                } catch (e: Exception) {
                    log("Fehler: ${e::class.simpleName}")
                    runCatching { reply(ex, 500, error("internal")) }
                } finally {
                    ex.close()
                    slots.release()
                }
            }
        }
    }

    fun start() = http.start()

    fun stop() {
        http.stop(0)
        pool.shutdownNow()
    }

    private fun handle(ex: HttpExchange) {
        val method = ex.requestMethod
        val path = ex.requestURI.rawPath
        if (path == "/v1/health" && method == "GET") return reply(ex, 200, """{"app":"pelmut-server","version":"$version","api":1,"features":[${features.joinToString(",") { "\"$it\"" }}]}""")

        // Der Suchteil gehört zur Prüfsumme, sonst ließe er sich unterwegs verändern.
        val signed = path + (ex.requestURI.rawQuery?.let { "?$it" } ?: "")
        val h = ex.requestHeaders
        val bodyHash = h.getFirst("X-Pelmut-Hash")
        ACCESS.matchEntire(path)?.let { return register(ex, it.groupValues[1], signed, bodyHash) }
        PICK.matchEntire(path)?.let { m ->
            if (invites == null || method != "GET") return reply(ex, 404, error("unknown"))
            if (guard?.let { g -> g.mayPick(sender(ex, g)) } == false) return reply(ex, 429, error("often"))
            return invites.take(m.groupValues[1])?.let { reply(ex, 200, it, "application/octet-stream") } ?: reply(ex, 404, error("expired"))
        }
        val offer = OFFER.matchEntire(path)?.takeIf { invites != null }
        val m = offer ?: ROUTE.matchEntire(path)
        val id = m?.groupValues?.get(1)
        if (id != null && id in guard?.blocked().orEmpty()) return reply(ex, 403, error("blocked"))
        val access = id?.let(store::accessOf)
        when (auth.check(method, signed, h.getFirst("X-Pelmut-Time"), bodyHash, h.getFirst("X-Pelmut-Auth"), id, access)) {
            Auth.Result.OK -> Unit
            Auth.Result.WRONG_CLOCK -> return reply(ex, 401, error("clock"))
            Auth.Result.DENIED -> {
                val t = System.currentTimeMillis()
                // Auf einem offenen Server fragt jeder neue Haushalt erst einmal, bevor er sich anmeldet, und Suchprogramme fragen ohne alles. Beides ist kein falsches Passwort.
                val expected = guard != null && (h.getFirst("X-Pelmut-Auth") == null || id != null && access == null)
                if (!expected && t - lastDenied > 60_000) { lastDenied = t; log("Anfrage mit falschem Passwort abgewiesen") }
                return reply(ex, 401, error("password"))
            }
        }

        if (m == null) return reply(ex, 404, error("unknown"))
        val household = m.groupValues[1]
        if (offer != null) return offer(ex, method, household, offer.groupValues[2].ifEmpty { null }, bodyHash)
        val whole = m.groupValues[2].isEmpty()
        val device = m.groupValues[3].ifEmpty { null }
        if (guard?.mayAsk(household, store.isParty(household)) == false) { discard(ex); return reply(ex, 429, error("often")) }
        val share = shares.computeIfAbsent(household) { Semaphore(MAX_PER_HOUSEHOLD) }
        if (!aside { share.tryAcquire(2, TimeUnit.SECONDS) }) { discard(ex); return reply(ex, 503, error("busy")) }
        try { serve(ex, method, household, whole, device, bodyHash, share, access) } finally {
            share.release()
            // Kommt genau jetzt eine Anfrage dazu, darf der Haushalt kurz etwas mehr. Das schadet nicht.
            if (share.availablePermits() == MAX_PER_HOUSEHOLD) shares.remove(household, share)
        }
    }

    /** Wartet auf das Netz, ohne anderen den Platz wegzunehmen. */
    private inline fun <T> aside(wait: () -> T): T {
        slots.release()
        try { return wait() } finally { slots.acquireUninterruptibly() }
    }

    /** Holt den Rest ab. Schlösse der Server die Verbindung vorher, käme beim Gerät statt der Begründung nur ein Abbruch an. */
    private fun discard(ex: HttpExchange) = aside { runCatching { val b = ByteArray(CHUNK); var left = 2L * maxBytes; while (left > 0) { val n = ex.requestBody.read(b); if (n < 0) break; left -= n } } }

    private class BusyException : Exception()

    /** Liest höchstens [maxBytes], sonst null. Der Speicher dafür bleibt bis zum Schließen belegt. */
    private inner class Incoming(declared: Long?) : AutoCloseable {
        private val alone = declared == null || declared > LARGE
        private var turn = false
        private var held = 0
        fun read(from: java.io.InputStream): ByteArray? {
            if (alone) { if (!large.tryAcquire(20, TimeUnit.SECONDS)) throw BusyException(); turn = true }
            val parts = ArrayList<ByteArray>()
            var size = 0
            while (true) {
                if (!alone) { if (!memory.tryAcquire(5, TimeUnit.SECONDS)) throw BusyException(); held++ }
                val part = from.readNBytes(CHUNK)
                size += part.size
                if (size > maxBytes) return null
                parts += part
                if (part.size < CHUNK) break
            }
            if (parts.size == 1) return parts[0]
            val all = ByteArray(size); var at = 0
            for (p in parts) { p.copyInto(all, at); at += p.size }
            return all
        }
        override fun close() { memory.release(held); if (turn) large.release() }
    }

    private fun serve(ex: HttpExchange, method: String, household: String, whole: Boolean, device: String?, bodyHash: String?, share: Semaphore, access: String?) {
        when {
            whole && method == "DELETE" -> {
                val body = aside { ex.requestBody.readNBytes(129) }
                if (body.isEmpty()) {
                    // Ein Gast soll nicht für alle löschen können.
                    if (store.hasOwner(household)) return reply(ex, 403, error("owner"))
                    store.erase(household)
                    return reply(ex, 200, "{}")
                }
                if (body.size > 128 || Auth.hash(body) != bodyHash) return reply(ex, 400, error("hash"))
                when (store.dissolve(household, body.decodeToString())) {
                    Store.Dissolution.OK -> { log("Eine Party wurde aufgelöst"); reply(ex, 200, """{"dissolved":true}""") }
                    Store.Dissolution.UNMARKED -> reply(ex, 409, error("unmarked"))
                    Store.Dissolution.WRONG -> reply(ex, 403, error("owner"))
                }
            }
            whole -> reply(ex, 405, error("method"))
            device == null && method == "GET" -> {
                val query = query(ex)
                val known = query["rev"]
                val wait = (query["wait"]?.toLongOrNull() ?: 0).coerceIn(0, MAX_WAIT_SECONDS)
                val list = if (known != null && wait > 0) {
                    if (!waiting.tryAcquire()) return reply(ex, 503, error("busy"))
                    share.release()
                    try { aside { store.awaitChange(household, known, wait * 1000) } } finally { waiting.release(); aside { share.acquireUninterruptibly() } }
                } else store.list(household)
                reply(ex, 200, json(list))
            }
            device != null && method == "GET" ->
                store.open(household, device)?.use { reply(ex, 200, it) } ?: reply(ex, 404, error("missing"))
            device != null && method == "PUT" -> {
                val declared = ex.requestHeaders.getFirst("Content-Length")?.toLongOrNull()
                if (declared != null && declared > maxBytes) { discard(ex); return reply(ex, 413, error("size")) }
                val entry = Incoming(declared).use { incoming ->
                    val body = try { aside { incoming.read(ex.requestBody) } } catch (e: BusyException) { discard(ex); throw e }
                    if (body == null) { discard(ex); return reply(ex, 413, error("size")) }
                    if (Auth.hash(body) != bodyHash) return reply(ex, 400, error("hash"))
                    store.write(household, device, body, access)
                }
                reply(ex, 200, """{"version":"${entry.version}"}""")
            }
            device != null && method == "DELETE" -> { store.delete(household, device); reply(ex, 200, "{}") }
            else -> reply(ex, 405, error("method"))
        }
    }

    private fun offer(ex: HttpExchange, method: String, household: String, ticket: String?, bodyHash: String?) {
        if (guard?.mayAsk(household) == false) return reply(ex, 429, error("often"))
        if (method == "DELETE") { invites!!.revoke(household, ticket); return reply(ex, 200, "{}") }
        if (method != "PUT" || ticket == null) return reply(ex, 405, error("method"))
        val body = aside { ex.requestBody.readNBytes(Invites.MAX_BYTES + 1) }
        if (Auth.hash(body) != bodyHash) return reply(ex, if (body.size > Invites.MAX_BYTES) 413 else 400, error(if (body.size > Invites.MAX_BYTES) "size" else "hash"))
        val until = query(ex)["until"]?.takeIf { it.length <= 11 }?.toLongOrNull()?.times(1000) ?: return reply(ex, 400, error("date"))
        when (invites!!.put(household, ticket, until, body)) {
            Invites.Put.OK -> reply(ex, 200, "{}")
            Invites.Put.DATE -> reply(ex, 400, error("date"))
            Invites.Put.SIZE -> reply(ex, 413, error("size"))
            Invites.Put.FULL -> reply(ex, 507, error("limit"))
            Invites.Put.UNKNOWN -> reply(ex, 404, error("missing"))
        }
    }

    private fun register(ex: HttpExchange, household: String, path: String, bodyHash: String?) {
        if (ex.requestMethod != "PUT") return reply(ex, 405, error("method"))
        val g = guard ?: return reply(ex, 403, error("closed"))
        if (household in g.blocked()) return reply(ex, 403, error("blocked"))
        val body = aside { ex.requestBody.readNBytes(65) }
        val key = body.decodeToString()
        if (!Auth.OWN_KEY.matches(key) || Auth.hash(body) != bodyHash) return reply(ex, 400, error("hash"))
        val time = ex.requestHeaders.getFirst("X-Pelmut-Time")
        val signature = ex.requestHeaders.getFirst("X-Pelmut-Auth")
        // Wer das Passwort des Betreibers kennt, darf einen damit angelegten Haushalt auf einen eigenen Zugang umstellen.
        val operator = auth.check("PUT", path, time, bodyHash, signature) == Auth.Result.OK
        if (!operator) when (auth.checkRegistration(path, time, bodyHash, signature, key)) {
            Auth.Result.OK -> Unit
            Auth.Result.WRONG_CLOCK -> return reply(ex, 401, error("clock"))
            Auth.Result.DENIED -> return reply(ex, 401, error("password"))
        }
        val from = sender(ex, g)
        val query = query(ex)
        val until = query["until"]?.takeIf { it.length <= 11 }?.toLongOrNull()?.times(1000)
        val result = try {
            store.register(household, key, claim = operator, until = until, owner = query["owner"]) { if (!g.mayRegister(from, party = until != null)) throw TooOftenException() }
        } catch (e: TooOftenException) {
            val t = System.currentTimeMillis()
            if (t - lastOften > 3_600_000) { lastOften = t; log("Von einem Anschluss kamen heute zu viele neue Haushalte") }
            return reply(ex, 429, error("often"))
        } catch (e: DateException) {
            // Stillschweigend ohne Ende anmelden hieße, die Party nie zu löschen.
            return reply(ex, 400, error("date"))
        }
        if (result == Store.Registration.OK) reply(ex, 200, "{}") else reply(ex, 409, error("taken"))
    }

    private fun sender(ex: HttpExchange, g: Guard) = g.addressHeader?.let { ex.requestHeaders.getFirst(it) } ?: ex.remoteAddress?.address?.hostAddress ?: "?"

    private class TooOftenException : Exception()

    private fun query(ex: HttpExchange): Map<String, String> = ex.requestURI.rawQuery.orEmpty().split('&')
        .filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    // Alle Werte bestehen nur aus Ziffern, Buchstaben und Bindestrichen, siehe Store. Maskieren ist deshalb unnötig.
    private fun json(l: Store.Listing) = l.entries.joinToString(",", """{"rev":"${l.revision}","devices":[""", "]}") {
        """{"id":"${it.device}","version":"${it.version}","size":${it.size},"updatedAt":${it.updatedAt}}"""
    }

    private fun error(code: String) = """{"error":"$code"}"""

    private fun reply(ex: HttpExchange, status: Int, body: String) = reply(ex, status, body.toByteArray(), "application/json")

    private fun reply(ex: HttpExchange, status: Int, body: ByteArray, type: String) { head(ex, type); ex.sendResponseHeaders(status, body.size.toLong()); ex.responseBody.use { it.write(body) } }

    /** Ein Datenstand, Stück für Stück von der Platte. Ein langsames Gerät hält so weder Platz noch Arbeitsspeicher fest. */
    private fun reply(ex: HttpExchange, status: Int, body: Store.Content) = aside {
        head(ex, "application/octet-stream")
        ex.sendResponseHeaders(status, body.size)
        ex.responseBody.use { body.stream.copyTo(it, CHUNK) }
    }

    private fun head(ex: HttpExchange, type: String) {
        ex.responseHeaders.set("Content-Type", type)
        ex.responseHeaders.set("Cache-Control", "no-store")
        // Daran erkennt die App, dass sie Gästen ein eigenes Passwort geben kann.
        ex.responseHeaders.set("X-Pelmut-Guests", "1")
        // Und daran, dass er Partys auflösen kann. Ein älterer Server verstünde den Befehl falsch und löschte nur bei sich.
        ex.responseHeaders.set("X-Pelmut-Dissolve", "1")
        // Seit 1.3.0 steht alles Weitere hier. So kann die App sagen, welche Fassung für etwas nötig wäre, ohne irgendwo nachzufragen.
        ex.responseHeaders.set("X-Pelmut-Server", version)
        ex.responseHeaders.set("X-Pelmut-Features", features.joinToString(" "))
    }

    companion object {
        const val DEFAULT_PORT = 47480
        private const val MAX_PARALLEL = 64
        /** Eine Party mit 50 Geräten holt eine Änderung fast gleichzeitig ab. */
        private const val MAX_PER_HOUSEHOLD = 32
        private const val CHUNK = 32 * 1024
        private const val LARGE = 1024 * 1024
        private const val MAX_WAIT_SECONDS = 50L
        private val ROUTE = Regex("/v1/households/([0-9a-f]{12})(/devices(?:/([A-Za-z0-9-]{1,64}))?)?")
        private val OFFER = Regex("/v1/households/([0-9a-f]{12})/invites(?:/([0-9a-f]{32}))?")
        private val PICK = Regex("/v1/invites/([0-9a-f]{32})")
        private val ACCESS = Regex("/v1/households/([0-9a-f]{12})/access")
    }
}
