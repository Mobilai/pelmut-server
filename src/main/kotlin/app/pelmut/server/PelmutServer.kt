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
) {
    private val http = HttpServer.create(InetSocketAddress(port), 0)
    /** Ab Java 21 leichte Threads: Jede geöffnete App hält eine Anfrage offen, und das können Tausende sein. */
    private val pool: ExecutorService = runCatching { Executors::class.java.getMethod("newVirtualThreadPerTaskExecutor").invoke(null) as ExecutorService }
        .getOrElse { Executors.newCachedThreadPool { r -> Thread(r, "pelmut-http").apply { isDaemon = true } } }
    /** Begrenzt gleichzeitige Anfragen, damit niemand den Speicher füllt. */
    private val slots = Semaphore(MAX_PARALLEL)
    /** Wer auf Änderungen wartet, belegt kaum etwas und zählt deshalb getrennt. */
    private val waiting = Semaphore(maxWaiting)
    private var lastDenied = 0L
    private var lastOften = 0L
    /** Was dieser Server kann. Die App fragt danach und nicht nach der Nummer. Neues hinten anfügen, nie etwas umbenennen. */
    private val features = listOfNotNull("guests", "dissolve", "party-devices", "open".takeIf { guard != null }, "party-dates".takeIf { guard != null })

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
                } catch (e: LimitException) {
                    runCatching { reply(ex, 507, error("limit")) }
                    log("Abgelehnt: ${e.message}")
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
        val m = ROUTE.matchEntire(path)
        val id = m?.groupValues?.get(1)
        if (id != null && id in guard?.blocked().orEmpty()) return reply(ex, 403, error("blocked"))
        when (auth.check(method, signed, h.getFirst("X-Pelmut-Time"), bodyHash, h.getFirst("X-Pelmut-Auth"), id, id?.let(store::accessOf))) {
            Auth.Result.OK -> Unit
            Auth.Result.WRONG_CLOCK -> return reply(ex, 401, error("clock"))
            Auth.Result.DENIED -> {
                val t = System.currentTimeMillis()
                if (t - lastDenied > 60_000) { lastDenied = t; log("Anfrage mit falschem Passwort abgewiesen") }
                return reply(ex, 401, error("password"))
            }
        }

        if (m == null) return reply(ex, 404, error("unknown"))
        val household = m.groupValues[1]
        val whole = m.groupValues[2].isEmpty()
        val device = m.groupValues[3].ifEmpty { null }
        if (guard?.mayAsk(household, store.isParty(household)) == false) return reply(ex, 429, error("often"))
        when {
            whole && method == "DELETE" -> {
                val body = ex.requestBody.readNBytes(129)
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
                    slots.release()
                    try { store.awaitChange(household, known, wait * 1000) } finally { waiting.release(); slots.acquireUninterruptibly() }
                } else store.list(household)
                reply(ex, 200, json(list))
            }
            device != null && method == "GET" ->
                store.read(household, device)?.let { reply(ex, 200, it, "application/octet-stream") } ?: reply(ex, 404, error("missing"))
            device != null && method == "PUT" -> {
                val declared = h.getFirst("Content-Length")?.toLongOrNull()
                if (declared != null && declared > maxBytes) return reply(ex, 413, error("size"))
                val body = ex.requestBody.readNBytes(maxBytes + 1)
                if (body.size > maxBytes) return reply(ex, 413, error("size"))
                if (Auth.hash(body) != bodyHash) return reply(ex, 400, error("hash"))
                val entry = store.write(household, device, body)
                reply(ex, 200, """{"version":"${entry.version}"}""")
            }
            device != null && method == "DELETE" -> { store.delete(household, device); reply(ex, 200, "{}") }
            else -> reply(ex, 405, error("method"))
        }
    }

    private fun register(ex: HttpExchange, household: String, path: String, bodyHash: String?) {
        if (ex.requestMethod != "PUT") return reply(ex, 405, error("method"))
        val g = guard ?: return reply(ex, 403, error("closed"))
        if (household in g.blocked()) return reply(ex, 403, error("blocked"))
        val body = ex.requestBody.readNBytes(65)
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

    private fun reply(ex: HttpExchange, status: Int, body: ByteArray, type: String) {
        ex.responseHeaders.set("Content-Type", type)
        ex.responseHeaders.set("Cache-Control", "no-store")
        // Daran erkennt die App, dass sie Gästen ein eigenes Passwort geben kann.
        ex.responseHeaders.set("X-Pelmut-Guests", "1")
        // Und daran, dass er Partys auflösen kann. Ein älterer Server verstünde den Befehl falsch und löschte nur bei sich.
        ex.responseHeaders.set("X-Pelmut-Dissolve", "1")
        // Seit 1.3.0 steht alles Weitere hier. So kann die App sagen, welche Fassung für etwas nötig wäre, ohne irgendwo nachzufragen.
        ex.responseHeaders.set("X-Pelmut-Server", version)
        ex.responseHeaders.set("X-Pelmut-Features", features.joinToString(" "))
        ex.sendResponseHeaders(status, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    companion object {
        const val DEFAULT_PORT = 47480
        private const val MAX_PARALLEL = 64
        private const val MAX_WAIT_SECONDS = 50L
        private val ROUTE = Regex("/v1/households/([0-9a-f]{12})(/devices(?:/([A-Za-z0-9-]{1,64}))?)?")
        private val ACCESS = Regex("/v1/households/([0-9a-f]{12})/access")
    }
}
