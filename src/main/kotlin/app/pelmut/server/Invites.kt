package app.pelmut.server

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Einladungen zum Abholen. Der Link trägt nur ein Geheimnis, aus dem die App die Abholnummer und den Schlüssel für den Inhalt berechnet.
 * Hier liegt der verschlüsselte Rest, lesen kann ihn der Server nicht. Nach dem Ablauf ist er weg, und der Link führt nirgendwohin.
 * Auf der Platte: data/invites/<Haushalt>-<Abholnummer>, erste Zeile das Ende, danach der Inhalt.
 */
class Invites(private val root: File, private val store: Store, private val now: () -> Long = System::currentTimeMillis) {
    private class Invite(val household: String, val until: Long, val data: ByteArray)
    enum class Put { OK, /** Zu weit in der Zukunft oder schon vorbei. */ DATE, SIZE, FULL, /** Den Haushalt gibt es hier nicht. */ UNKNOWN }

    private val all = HashMap<String, Invite>()

    init {
        root.mkdirs()
        root.listFiles().orEmpty().forEach { f ->
            val m = NAME.matchEntire(f.name)
            val invite = if (m == null) null else runCatching { f.readBytes().let { b -> val line = b.indexOf('\n'.code.toByte()); Invite(m.groupValues[1], b.decodeToString(0, line).toLong(), b.copyOfRange(line + 1, b.size)) } }.getOrNull()
            if (m == null || invite == null) f.delete() else all[m.groupValues[2]] = invite
        }
        prune()
    }

    /** Dieselbe Nummer noch einmal ersetzt die Einladung, aber nur für ihren eigenen Haushalt. */
    @Synchronized fun put(household: String, ticket: String, until: Long, data: ByteArray): Put {
        prune()
        if (!store.alive(household)) return Put.UNKNOWN
        if (data.isEmpty() || data.size > MAX_BYTES) return Put.SIZE
        // Zu einer Party lädt man oft Monate vorher ein. Länger als sie selbst gilt aber keine Einladung.
        val last = store.untilOf(household) ?: (now() + MAX_MS)
        if (until <= now() || until > last + SLACK_MS) return Put.DATE
        val old = all[ticket]
        if (old != null && old.household != household) return Put.UNKNOWN
        if (old == null && all.values.count { it.household == household } >= MAX_PER_HOUSEHOLD) return Put.FULL
        val target = File(root, "$household-$ticket"); val temp = File(root, "$ticket.tmp")
        temp.writeBytes("$until\n".toByteArray() + data)
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        all[ticket] = Invite(household, until, data)
        return Put.OK
    }

    /** null = abgelaufen, zurückgezogen, oder den Haushalt gibt es nicht mehr. Welches davon, erfährt niemand. */
    @Synchronized fun take(ticket: String): ByteArray? { follow(); return all[ticket]?.takeIf { it.until > now() && store.alive(it.household) }?.data }

    /** Zieht eine Einladung zurück, ohne [ticket] alle dieses Haushalts. */
    @Synchronized fun revoke(household: String, ticket: String? = null) =
        all.filter { (t, i) -> i.household == household && (ticket == null || t == ticket) }.forEach { (t, i) -> drop(t, i) }

    @Synchronized fun prune() { follow(); all.filter { (_, i) -> i.until <= now() || !store.alive(i.household) }.forEach { (t, i) -> drop(t, i) } }

    /** Einladungen gehen mit ihrem Haushalt, auch wenn der sich gleich danach neu anmeldet. */
    private fun follow() { while (true) revoke(store.departed.poll() ?: return) }

    private fun drop(ticket: String, i: Invite) { all.remove(ticket); File(root, "${i.household}-$ticket").delete() }

    companion object {
        const val MAX_MS = 7 * 86_400_000L
        /** Die Uhr des Geräts darf ein wenig vorgehen. */
        const val SLACK_MS = 900_000L
        const val MAX_BYTES = 4096
        const val MAX_PER_HOUSEHOLD = 10
        val NAME = Regex("([0-9a-f]{12})-([0-9a-f]{32})")
    }
}
