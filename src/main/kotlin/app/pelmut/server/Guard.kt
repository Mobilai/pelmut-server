package app.pelmut.server

import java.io.File

/**
 * Regeln für einen Server, bei dem sich Haushalte selbst anmelden dürfen. IP-Adressen stehen nur im Arbeitsspeicher,
 * höchstens einen Tag und nur, um zu viele Anmeldungen zu bremsen.
 */
class Guard(
    /** Kopfzeile mit der Adresse des Geräts, wenn ein Dienst wie Cloudflare davor steht. Nur setzen, wenn niemand daran vorbeikommt. */
    val addressHeader: String? = null,
    private val newPerDay: Int = 10,
    /** Davon höchstens so viele Partys. */
    private val partiesPerDay: Int = 3,
    private val requestsPerMinute: Int = 300,
    private val blockedFile: File? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Count(var since: Long, var n: Int = 0)

    private val registrations = HashMap<String, Count>()
    private val parties = HashMap<String, Count>()
    private val requests = HashMap<String, Count>()

    /** Zählt eine neue Anmeldung. false = von dieser Adresse kamen heute schon genug. */
    @Synchronized fun mayRegister(address: String, party: Boolean = false): Boolean =
        (!party || parties.allow(network(address), 86_400_000L, partiesPerDay)) && registrations.allow(network(address), 86_400_000L, newPerDay)


    /** Bei einer Party holen viele Geräte dieselbe Änderung ab. */
    @Synchronized fun mayAsk(household: String, party: Boolean = false): Boolean = requests.allow(household, 60_000L, if (party) requestsPerMinute * 10 else requestsPerMinute)

    private fun HashMap<String, Count>.allow(key: String, window: Long, max: Int): Boolean {
        val t = now()
        if (size > 10_000) entries.removeIf { t - it.value.since > window }
        val c = getOrPut(key) { Count(t) }
        if (t - c.since > window) { c.since = t; c.n = 0 }
        return ++c.n <= max
    }

    /** Ein Anschluss hat bei IPv6 Milliarden Adressen, gemeinsam sind ihnen die ersten vier Blöcke. */
    fun network(address: String): String {
        if (':' !in address) return address
        val b = runCatching { java.net.InetAddress.getByName(address.substringBefore('%')).address }.getOrNull() ?: return address
        return if (b.size == 16) b.take(8).joinToString("") { "%02x".format(it) } else address
    }

    private var blockedAt = -1L
    private var blockedIds = emptySet<String>()

    /** Gesperrte Haushalte, eine Kennung je Zeile. Änderungen gelten ohne Neustart. */
    @Synchronized fun blocked(): Set<String> {
        val at = blockedFile?.lastModified() ?: return emptySet()
        if (at != blockedAt) { blockedIds = readBlocked(blockedFile); blockedAt = at }
        return blockedIds
    }

    companion object {
        fun readBlocked(file: File): Set<String> = if (file.exists()) file.readLines().map { it.trim() }.filter { Store.HOUSEHOLD.matches(it) }.toSet() else emptySet()
    }
}
