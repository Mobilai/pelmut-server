package app.pelmut.server

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Ein hinterlegter Datenstand. Der Inhalt ist verschlüsselt, der Server kennt nur Größe und Zeitpunkt. */
data class Entry(val device: String, val version: String, val size: Long, val updatedAt: Long)

class LimitException(message: String) : Exception(message)

/** Das Ende der Party liegt weiter in der Zukunft, als der Server mitmacht. */
class DateException : Exception()

/** Der Haushalt hat seine Daten hier gelöscht. Seine Geräte sollen aufhören, statt sie wieder hochzuladen. */
class GoneException(/** Gesetzt, wenn eine Party aufgelöst wurde: das offengelegte Geheimnis dessen, der sie angelegt hat. */ val secret: String? = null) : Exception()

/** Seit der Prüfung des Zugangs hat der Server diesen Haushalt vergessen. Das Gerät muss ihn neu anmelden. */
class VanishedException : Exception()

/**
 * Ablage auf der Platte: data/households/<Haushalt>/<Gerät>.bin, daneben „access“ mit dem Schlüssel, mit dem sich der
 * Haushalt angemeldet hat, und „gone“, wenn er sich gelöscht hat. Bei einer Party stehen dort auch „until“ (Ende), „owner“
 * (Kennzeichen dessen, der sie angelegt hat) und nach dem Auflösen „dissolved“ (dessen Geheimnis). Bewusst ohne Datenbank, eine Sicherung ist
 * ein Kopieren des Ordners. Geht alles verloren, laden die Geräte ihren Stand beim nächsten Abgleich neu hoch.
 */
class Store(
    private val root: File,
    /** [AUTO]: so viele, wie Platz haben. */
    private val maxHouseholds: Int,
    private val maxDevices: Int,
    private val now: () -> Long = System::currentTimeMillis,
    /** Grenzen für alles zusammen und je Haushalt, in Byte. [AUTO] für alles: wächst mit der Platte. */
    private val maxTotal: Long = Long.MAX_VALUE,
    private val maxPerHousehold: Long = Long.MAX_VALUE,
    /** Ein Haushalt mit Enddatum, etwa für eine Party, darf mehr Geräte haben. Dafür verschwindet er danach von selbst. */
    private val maxPartyDevices: Int = maxDevices,
    /** Höchstens dieser Anteil gehört Partys. Sie sind schnell angelegt und sollen den Haushalten nie den Platz nehmen. */
    private val partyShare: Double = 1.0,
    /** So lange sammelt der Server geänderte Stände im Arbeitsspeicher, statt jeden gleich zu schreiben. 0 = sofort schreiben. */
    private val saveAfterMs: Long = 0,
    /** Mehr sammelt er nicht an, dann schreibt er doch sofort. */
    private val maxPending: Long = Runtime.getRuntime().maxMemory() / 8,
    private val disk: () -> Disk = { Disk(root.usableSpace, root.totalSpace) },
    private val log: (String) -> Unit = {},
) {
    /** Freier und gesamter Platz auf der Platte, in Byte. */
    data class Disk(val free: Long, val size: Long) {
        /** Ab hier nimmt ein mitwachsender Server keine neuen Haushalte mehr auf: ein Fünftel der Platte, auf großen genügen 2 GB. */
        val keepForOld: Long get() = minOf(size / 5, 2048 * MB)
        /** Und erst hier auch nichts Größeres von denen, die schon da sind. */
        val keepFree: Long get() = minOf(size / 20, 512 * MB)
        private companion object { const val MB = 1024L * 1024 }
    }

    private inner class Household {
        val entries = sortedMapOf<String, Entry>()
        var revision = ++changes
        var access: String? = null
        var accessAt = 0L
        var goneAt: Long? = null
        /** Ende eines Haushalts auf Zeit. Steht seit der Anmeldung fest. */
        var until: Long? = null
        /** Kennzeichen dessen, der die Party angelegt hat. Nur wer das Geheimnis dahinter kennt, darf sie auflösen. */
        var owner: String? = null
        /** Aufgelöst: Übrig ist nur noch dieser Vermerk mit dem Geheimnis, damit jedes Gerät den Befehl selbst prüfen kann. */
        var dissolved: String? = null
        val changed = lock.newCondition()!!
        val bytes get() = entries.values.sumOf { it.size }
    }

    // Kein synchronized: Darauf wartende Anfragen würden sonst je einen ganzen Betriebssystem-Thread festhalten.
    private val lock = ReentrantLock()
    /** Zählt über alle Haushalte. Finge jeder bei null an, trüge ein gelöschter und neu angemeldeter wieder alte Nummern, und wartende Geräte verpassten Neues. */
    private var changes = 0L
    private val households = HashMap<String, Household>()
    private val appeared = lock.newCondition()!!
    private var total = 0L
    /** Neue Stände, die noch nicht auf der Platte sind. Gehen sie bei einem Stromausfall verloren, laden die Geräte sie neu hoch. */
    private val pending = LinkedHashMap<Pair<String, String>, ByteArray>()
    private var pendingBytes = 0L
    private val flushing = Any()
    /** Unterscheidet Serverstarts, damit wartende Geräte nach einem Neustart sofort neu nachsehen. */
    private val epoch = now().toString(36)

    init {
        root.mkdirs()
        check(root.isDirectory && root.canWrite()) { "Kein Schreibzugriff auf $root" }
        root.listFiles { f -> f.isDirectory && HOUSEHOLD.matches(f.name) }.orEmpty().forEach { dir ->
            val h = Household()
            dir.listFiles().orEmpty().forEach { f ->
                val id = f.name.removeSuffix(".bin")
                if (f.name.endsWith(".bin") && DEVICE.matches(id)) h.entries[id] = Entry(id, version(f.readBytes()), f.length(), f.lastModified())
                else if (f.name.endsWith(".tmp")) f.delete() // abgebrochener Schreibvorgang
                else if (f.name == ACCESS) { h.access = f.readText().trim().takeIf { Auth.OWN_KEY.matches(it) }; h.accessAt = f.lastModified() }
                else if (f.name == GONE) h.goneAt = f.lastModified()
                else if (f.name == UNTIL) h.until = f.readText().trim().toLongOrNull()
                else if (f.name == OWNER) h.owner = f.readText().trim().takeIf { MARK.matches(it) }
                else if (f.name == DISSOLVED) h.dissolved = f.readText().trim().takeIf { SECRET.matches(it) }
            }
            // Beim Auflösen kam ein Neustart dazwischen: Die Daten müssen trotzdem weg.
            if (h.dissolved != null) { h.entries.keys.forEach { File(dir, "$it.bin").delete() }; h.entries.clear() }
            if (h.entries.isNotEmpty() || h.access != null) { households[dir.name] = h; total += h.bytes }
        }
    }

    /** Haushalte, die gerade verschwunden sind. Als Schlange statt als Aufruf, damit sich die Sperren hier und bei den Einladungen nie gegenseitig aufhalten. */
    val departed = java.util.concurrent.ConcurrentLinkedQueue<String>()

    data class Listing(val revision: String, val entries: List<Entry>)

    fun isParty(household: String): Boolean = lock.withLock { households[household]?.until != null }

    /** Ist hier angemeldet oder hat hier Stände, und wurde nicht gelöscht. */
    fun alive(household: String): Boolean = lock.withLock { households[household]?.let { it.goneAt == null && it.dissolved == null } == true }

    fun untilOf(household: String): Long? = lock.withLock { households[household]?.until }

    /** Hat diese Party jemanden, der allein über ihre Daten hier bestimmt? */
    fun hasOwner(household: String): Boolean = lock.withLock { households[household]?.also { h -> h.dissolved?.let { throw GoneException(it) } }?.owner != null }

    fun accessOf(household: String): String? = lock.withLock { households[household]?.access }

    enum class Registration { OK, TAKEN }

    /**
     * Ein Haushalt meldet sich mit einem eigenen Schlüssel an. Der erste gewinnt, danach kommt nur noch hinein, wer ihn kennt.
     * Eine erneute Anmeldung mit demselben Schlüssel hebt eine Löschung wieder auf. [claim] stellt einen Haushalt um, der noch keinen eigenen hat. [onNew] läuft nur, wenn dafür ein Platz gebraucht wird.
     * [until] und [owner] zählen nur bei der ersten Anmeldung. Sonst könnte ein Gast das Ende verschieben oder die Party an sich nehmen.
     */
    fun register(household: String, key: String, claim: Boolean = false, until: Long? = null, owner: String? = null, onNew: () -> Unit = {}): Registration = lock.withLock {
        val h = households[household]
        if (h != null) {
            if (h.access == null && claim) { saveAccess(household, h, key); changed(h) }
            if (h.access != key) return Registration.TAKEN
            // Eine aufgelöste Party lebt nicht wieder auf.
            h.dissolved?.let { throw GoneException(it) }
            if (h.goneAt != null) { h.goneAt = null; File(File(root, household), GONE).delete() }
            return Registration.OK
        }
        if (until != null && until - now() > MAX_PARTY_MS) throw DateException()
        val party = until != null && until > now()
        room(party)
        onNew()
        households[household] = Household().also { h2 ->
            saveAccess(household, h2, key)
            h2.until = until?.takeIf { it > now() && it - now() <= MAX_PARTY_MS }?.also { File(File(root, household), UNTIL).writeText("$it") }
            if (h2.until != null) h2.owner = owner?.takeIf { MARK.matches(it) }?.also { File(File(root, household), OWNER).writeText(it) }
        }
        Registration.OK
    }

    /** Mit [AUTO] begrenzt nur noch der Arbeitsspeicher, denn von jedem Haushalt bleibt ein wenig darin. */
    private val mostHouseholds: Int get() = if (maxHouseholds != AUTO) maxHouseholds else (Runtime.getRuntime().maxMemory() / 2 / HOUSEHOLD_RAM).toInt()

    /** Ist noch Platz für einen neuen Haushalt? Wächst der Server mit, endet das früher als für die, die schon da sind: Ihr Abgleich geht vor. */
    private fun room(party: Boolean) {
        val full = households.size >= mostHouseholds || maxTotal == AUTO.toLong() && disk().let { it.free - pendingBytes < it.keepForOld }
        if (full) throw LimitException("Dieser Server nimmt keine weiteren Haushalte auf")
        if (party && partyShare < 1.0 && (parties().size >= maxOf(1.0, mostHouseholds * partyShare) || parties().sumOf { it.bytes } >= capacity() * partyShare)) throw LimitException("Für weitere Partys ist gerade kein Platz")
    }

    private fun parties() = households.values.filter { it.until != null && it.dissolved == null }

    /** Wie viel alle zusammen belegen dürfen. */
    private fun capacity(): Long = if (maxTotal != AUTO.toLong()) maxTotal else disk().let { total + maxOf(0L, it.free - pendingBytes - it.keepForOld) }

    private fun fits(more: Long): Boolean = if (maxTotal != AUTO.toLong()) total + more <= maxTotal else disk().let { it.free - pendingBytes - more >= it.keepFree }

    private fun saveAccess(household: String, h: Household, key: String) {
        val file = File(File(root, household).apply { mkdirs() }, ACCESS)
        file.writeText(key)
        runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
        h.access = key
        h.accessAt = now()
    }

    fun list(household: String): Listing = lock.withLock {
        val h = households[household]
        check(h)
        Listing("$epoch-${h?.revision ?: 0}", h?.entries?.values?.toList().orEmpty())
    }

    private fun check(h: Household?) { if (h?.dissolved != null || h?.goneAt != null) throw GoneException(h.dissolved) }

    /** Wartet, bis sich der Haushalt gegenüber [known] ändert, höchstens [waitMs]. */
    fun awaitChange(household: String, known: String, waitMs: Long): Listing = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (list(household).revision == known && left > 0) left = (households[household]?.changed ?: appeared).awaitNanos(left)
        list(household)
    }

    class Content(val size: Long, val stream: java.io.InputStream) : AutoCloseable { override fun close() = stream.close() }

    /** Gelesen wird ohne Sperre. Weil Schreiben erst daneben ablegt und dann umbenennt, ist der Inhalt immer vollständig. */
    fun open(household: String, device: String): Content? {
        lock.withLock { check(households[household]); pending[household to device]?.let { return Content(it.size.toLong(), it.inputStream()) }; if (households[household]?.entries?.containsKey(device) != true) return null }
        // Größe und Inhalt aus derselben geöffneten Datei: Wird sie währenddessen ersetzt, kommt noch ganz die alte an.
        return try { java.io.FileInputStream(file(household, device)).let { Content(it.channel.size(), it) } } catch (e: java.io.FileNotFoundException) { null }
    }

    fun read(household: String, device: String): ByteArray? = open(household, device)?.use { it.stream.readBytes() }

    /**
     * [access]: der Zugang, mit dem die Anfrage geprüft wurde. Langsame Geräte laden sekundenlang hoch, und so lange kann das letzte andere
     * Gerät gegangen sein. Ohne diese Prüfung entstünde der Haushalt ohne Zugang neu, und niemand käme mehr hinein.
     */
    fun write(household: String, device: String, data: ByteArray, access: String? = null): Entry = lock.withLock {
        val existing = households[household]
        check(existing)
        if (access != null && existing?.access != access) throw VanishedException()
        if (existing == null) room(party = false)
        if (existing != null && device !in existing.entries && existing.entries.size >= if (existing.until != null) maxPartyDevices else maxDevices) throw LimitException("Zu viele Geräte in diesem Haushalt")
        val more = data.size - (existing?.entries?.get(device)?.size ?: 0)
        if (more > 0 && !fits(more.toLong())) throw LimitException("Der Speicher des Servers ist voll")
        if (more > 0 && (existing?.bytes ?: 0) + more > maxPerHousehold) throw LimitException("Dieser Haushalt belegt zu viel Speicher")
        if (more > 0 && partyShare < 1.0 && existing?.until != null && parties().sumOf { it.bytes } + more > capacity() * partyShare) throw LimitException("Partys belegen schon ihren ganzen Anteil am Speicher")
        val later = saveAfterMs > 0 && pendingBytes + data.size <= maxPending
        // Klappt das Schreiben nicht, gilt weiter der vorige Stand, auch wenn er erst im Arbeitsspeicher liegt.
        if (!later) save(household, device, data)
        forgetPending(household, device)
        if (later) { pending[household to device] = data; pendingBytes += data.size }
        val h = existing ?: Household().also { households[household] = it; appeared.signalAll() }
        total += more
        Entry(device, version(data), data.size.toLong(), now()).also { h.entries[device] = it; changed(h) }
    }

    private fun forgetPending(household: String, device: String) { pending.remove(household to device)?.let { pendingBytes -= it.size } }

    private fun save(household: String, device: String, data: ByteArray) {
        val target = file(household, device)
        target.parentFile.mkdirs()
        // Erst daneben schreiben, dann umbenennen: Ein Stromausfall hinterlässt nie eine halbe Datei.
        val temp = File(target.parentFile, "$device.tmp")
        temp.outputStream().use { data.inputStream().copyTo(it, 64 * 1024); it.fd.sync() }
        move(temp, target)
    }

    /**
     * Schreibt Gesammeltes auf die Platte. Das langsame Schreiben läuft ohne Sperre, damit der Abgleich dabei nicht stockt. Erst das
     * Umbenennen prüft, ob der Stand noch gilt: Inzwischen kann ein neuerer da sein, oder der Haushalt ist gelöscht.
     */
    fun flush() = synchronized(flushing) {
        for ((key, data) in lock.withLock { pending.toList() }) {
            val (household, device) = key
            val target = file(household, device)
            val temp = File(target.parentFile, "$device.neu.tmp")
            val written = runCatching { target.parentFile.mkdirs(); temp.outputStream().use { data.inputStream().copyTo(it, 64 * 1024); it.fd.sync() } }
            lock.withLock {
                if (pending[key] !== data) {
                    temp.delete()
                    if (household !in households) target.parentFile.delete()
                } else if (written.isSuccess && runCatching { move(temp, target) }.isSuccess) {
                    forgetPending(household, device)
                } else { temp.delete(); log("Ein Stand ließ sich nicht speichern, nächster Versuch folgt") }
            }
        }
    }

    private fun move(temp: File, target: File) {
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun delete(household: String, device: String): Boolean = lock.withLock {
        val h = households[household] ?: return false
        h.dissolved?.let { throw GoneException(it) }
        val old = h.entries.remove(device) ?: return false
        total -= old.size
        forgetPending(household, device)
        file(household, device).delete()
        changed(h)
        // Eine Party mit Kennzeichen bleibt angemeldet. Sonst könnte ein Gast sie leeren und mit seinem eigenen neu anmelden.
        if (h.entries.isEmpty() && h.goneAt == null && h.owner == null) forget(household)
        true
    }

    /**
     * Löscht alles, was ein Haushalt hier abgelegt hat. Bei selbst angemeldeten bleibt ein Vermerk, damit seine übrigen
     * Geräte davon erfahren und nicht alles wieder hochladen.
     */
    fun erase(household: String): Boolean = lock.withLock {
        val h = households[household] ?: return false
        h.dissolved?.let { throw GoneException(it) }
        clear(household, h)
        if (h.access == null) forget(household) else { File(File(root, household), GONE).writeText(""); h.goneAt = now() }
        changed(h)
        true
    }

    private fun clear(household: String, h: Household) {
        departed += household
        h.entries.keys.toList().forEach { forgetPending(household, it); file(household, it).delete() }
        total -= h.bytes
        h.entries.clear()
    }

    enum class Dissolution { OK, /** Von wem diese Party ist, weiß der Server nicht. Er löscht dann nichts. */ UNMARKED, WRONG }

    /**
     * Löst eine Party für alle auf, wenn [secret] zum Kennzeichen aus der Anmeldung passt. Alle Stände verschwinden sofort. Übrig
     * bleibt ein Vermerk mit dem Geheimnis, bis alle Geräte die Party ohnehin selbst gelöscht haben.
     */
    fun dissolve(household: String, secret: String): Dissolution = lock.withLock {
        val h = households[household] ?: return Dissolution.UNMARKED
        h.dissolved?.let { throw GoneException(it) }
        val owner = h.owner ?: return Dissolution.UNMARKED
        if (!SECRET.matches(secret) || !MessageDigest.isEqual(markOf(secret).toByteArray(), owner.toByteArray())) return Dissolution.WRONG
        // Zuerst der Vermerk: Geht danach der Strom aus, räumt der nächste Start den Rest weg.
        val note = File(File(root, household), DISSOLVED)
        note.outputStream().use { it.write(secret.toByteArray()); it.fd.sync() }
        h.dissolved = secret
        clear(household, h)
        h.goneAt = null; File(File(root, household), GONE).delete()
        changed(h)
        Dissolution.OK
    }

    private fun forget(household: String) {
        departed += household
        households.remove(household)
        val dir = File(root, household)
        File(dir, ACCESS).delete(); File(dir, GONE).delete(); File(dir, UNTIL).delete(); File(dir, OWNER).delete(); File(dir, DISSOLVED).delete()
        dir.delete()
    }

    /**
     * Entfernt Stände von Geräten, die sich lange nicht gemeldet haben, und Anmeldungen, denen nie etwas folgte. Haushalte mit nur einem
     * Gerät gehen schon nach [aloneMs]: Dort gleicht niemand etwas ab. Partys bleiben bis zu ihrem Ende, sie entstehen oft lange vorher.
     * Ein lebendes Gerät meldet sich einfach neu an und lädt seinen Stand wieder hoch.
     */
    fun prune(olderThanMs: Long, blocked: Set<String> = emptySet(), aloneMs: Long = olderThanMs): Int = lock.withLock {
        val limit = now() - olderThanMs
        blocked.forEach { b -> if (households[b]?.entries?.isNotEmpty() == true) erase(b) }
        // Ein Tag Luft, damit auch Geräte mit falscher Uhr noch das Letzte mitbekommen.
        val over = households.filter { (id, h) -> id !in blocked && h.until?.let { it + PARTY_GRACE_MS < now() } == true }
        for ((id, h) in over) {
            if (h.entries.isNotEmpty()) { clear(id, h); changed(h) }
            // Wer sie angelegt hat, kann sie auch jetzt noch auflösen. So lange weiß der Server, dass es sie gab.
            if (h.owner == null || h.until!! + PARTY_NOTE_MS < now()) forget(id)
        }
        val alone = now() - minOf(aloneMs, olderThanMs)
        val old = households.filterValues { it.until == null }.flatMap { (id, h) -> h.entries.values.filter { it.updatedAt < if (h.entries.size == 1) alone else limit }.map { id to it.device } }.count { (id, device) -> delete(id, device) }
        households.filter { (id, h) -> id !in blocked && h.owner == null && h.entries.isEmpty() && (h.goneAt?.let { it < limit } ?: (h.accessAt < now() - UNUSED_MS)) }.keys.toList().forEach(::forget)
        old
    }

    fun summary(): Pair<Int, Int> = lock.withLock { households.size to households.values.sumOf { it.entries.size } }

    private fun changed(h: Household) {
        h.revision = ++changes
        h.changed.signalAll()
    }

    private fun file(household: String, device: String): File {
        // Zweite Sicherung neben der Prüfung der Adresse: Namen dürfen nie aus dem Ordner herausführen.
        require(HOUSEHOLD.matches(household) && DEVICE.matches(device))
        return File(File(root, household), "$device.bin")
    }

    private fun version(data: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(data).take(12).joinToString("") { "%02x".format(it) }

    companion object {
        val HOUSEHOLD = Regex("[0-9a-f]{12}")
        val DEVICE = Regex("[A-Za-z0-9-]{1,64}")
        private const val ACCESS = "access"
        private const val GONE = "gone"
        private const val UNTIL = "until"
        private const val OWNER = "owner"
        private const val DISSOLVED = "dissolved"
        val MARK = Regex("[0-9a-f]{64}")
        val SECRET = Regex("[A-Za-z0-9_-]{43}")

        /** Muss dasselbe ergeben wie `PartyOwner.mark` in der App. Diese Zeichenkette nie ändern. */
        fun markOf(secret: String): String = Auth.hash("pelmut-party-owner-v1:$secret".toByteArray())

        /** Sieben Tage nach dem Ende hat jedes Gerät die Party gelöscht, dazu ein Tag Luft für falsche Uhren. */
        const val PARTY_NOTE_MS = 8 * 86_400_000L
        /** Bis zu sechs Monate vor der Party und einen Monat danach. */
        const val MAX_PARTY_MS = 215 * 86_400_000L
        /** Statt einer festen Grenze: Der Server wächst mit seinem Platz. */
        const val AUTO = 0
        private const val HOUSEHOLD_RAM = 8 * 1024L
        const val PARTY_GRACE_MS = 86_400_000L
        private const val UNUSED_MS = 86_400_000L
    }
}
