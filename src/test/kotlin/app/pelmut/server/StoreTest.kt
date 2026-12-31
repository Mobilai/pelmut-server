package app.pelmut.server

import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sammeln statt sofort schreiben, mitwachsende Grenzen und der Anteil für Partys. */
class StoreTest {
    private val dir: File = Files.createTempDirectory("pelmut-store").toFile()
    private val day = 86_400_000L
    private var t = 1_800_000_000_000L
    private val key = "1".repeat(64)
    private fun id(n: Int) = "%012x".format(n)
    private fun bytes(n: Int, v: Int = 1) = ByteArray(n) { v.toByte() }
    private fun onDisk(h: String, d: String) = File(dir, "$h/$d.bin")
    private fun refused(what: () -> Unit) = runCatching(what).exceptionOrNull() is LimitException

    @Test
    fun collectedStatesAreThereAtOnceAndOnDiskLater() {
        val s = Store(dir, 5, 5, { t }, saveAfterMs = 1000)
        s.register(id(1), key)
        val v1 = s.write(id(1), "a", bytes(10)); val v2 = s.write(id(1), "a", bytes(20, 2))
        assertContentEquals(bytes(20, 2), s.read(id(1), "a")); assertEquals(v2.version, s.list(id(1)).entries.single().version); assertTrue(v1.version != v2.version)
        assertFalse(onDisk(id(1), "a").exists())
        s.flush(); assertContentEquals(bytes(20, 2), onDisk(id(1), "a").readBytes()); assertContentEquals(bytes(20, 2), s.read(id(1), "a"))
        // Wie nach einem Stromausfall: Das Neue fehlt, das Alte ist ganz, und an der Version sieht das Gerät, dass es neu hochladen muss.
        s.write(id(1), "a", bytes(30, 3))
        val again = Store(dir, 5, 5, { t }); assertEquals(v2.version, again.list(id(1)).entries.single().version); assertEquals(key, again.accessOf(id(1)))
    }

    @Test
    fun deletedNeverComesBack() {
        val s = Store(dir, 5, 5, { t }, saveAfterMs = 1000)
        listOf(1, 2, 3).forEach { s.register(id(it), key); s.write(id(it), "a", bytes(10)) }
        val secret = "s".repeat(43); s.register(id(4), key, until = t + day, owner = Store.markOf(secret)); s.write(id(4), "a", bytes(10))
        s.erase(id(1)); s.delete(id(2), "a"); assertEquals(Store.Dissolution.OK, s.dissolve(id(4), secret))
        s.flush()
        assertEquals(listOf(id(3)), dir.listFiles()!!.filter { d -> d.listFiles()!!.any { it.name.endsWith(".bin") } }.map { it.name })
        assertTrue(dir.walk().none { it.name.endsWith(".tmp") })
        assertEquals(10L, dir.walk().filter { it.name.endsWith(".bin") }.sumOf { it.length() })
    }

    @Test
    fun tooMuchToCollectIsWrittenAtOnce() {
        val s = Store(dir, 5, 5, { t }, saveAfterMs = 1000, maxPending = 15)
        s.write(id(1), "a", bytes(10)); s.write(id(1), "b", bytes(10))
        assertFalse(onDisk(id(1), "a").exists()); assertTrue(onDisk(id(1), "b").exists())
        s.flush(); s.write(id(1), "c", bytes(12)); assertFalse(onDisk(id(1), "c").exists())
    }

    /** Schreiben, Löschen und Sichern gleichzeitig: Am Ende steht auf der Platte genau, was der Server kennt. */
    @Test
    fun savingWhileOthersWrite() {
        val s = Store(dir, 50, 50, { t }, saveAfterMs = 1000)
        val work = (1..6).map { n -> thread { repeat(120) { i -> s.write(id(n), "g${i % 3}", bytes(50 + i, i)); if (i % 17 == 0) s.delete(id(n), "g1") } } } + thread { repeat(60) { s.flush() } } + thread { repeat(60) { s.flush() } }
        work.forEach { it.join() }; s.flush()
        val again = Store(dir, 50, 50, { t })
        for (n in 1..6) assertEquals(s.list(id(n)).entries.map { it.device to it.version }, again.list(id(n)).entries.map { it.device to it.version })
        assertTrue(dir.walk().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun growsWithTheDiskAndKeepsRoomForThoseAlreadyThere() {
        var free = 1000L
        val s = Store(dir, Store.AUTO, 5, { t }, maxTotal = Store.AUTO.toLong(), disk = { Store.Disk(free, 1000) })
        repeat(300) { s.register(id(it), key) }; s.write(id(0), "a", bytes(100))
        free = 150; assertTrue(refused { s.register(id(999), key) })
        // Wer schon da ist, gleicht weiter ab.
        s.write(id(0), "a", bytes(150)); s.write(id(1), "a", bytes(100))
        free = 60; assertTrue(refused { s.write(id(2), "a", bytes(20)) }); s.write(id(0), "a", bytes(150, 2))
        // Mehr Platz, und es geht ohne Neustart weiter.
        free = 5000; s.register(id(999), key)
        // Auf einer großen Platte genügt eine feste Reserve, sonst lägen Hunderte GB brach.
        val big = Store.Disk(39L shl 30, 252L shl 30); assertTrue(big.free > big.keepForOld); assertEquals(2L shl 30, big.keepForOld)
    }

    @Test
    fun partiesOnlyGetTheirShare() {
        val s = Store(dir, 8, 5, { t }, maxTotal = 1000, partyShare = 0.25)
        s.register(id(1), key, until = t + 200 * day); s.register(id(2), key, until = t + day)
        assertTrue(refused { s.register(id(3), key, until = t + day) }); s.register(id(4), key)
        s.write(id(1), "a", bytes(200)); assertTrue(refused { s.write(id(2), "a", bytes(100)) }); s.write(id(4), "a", bytes(700))
        // Ist eine vorbei, wird ihr Platz frei.
        t += 3 * day; s.prune(180 * day); s.register(id(3), key, until = t + day)
        assertTrue(s.isParty(id(1))); assertNull(s.accessOf(id(2)))
    }

    @Test
    fun aFailedSaveIsTriedAgain() {
        val s = Store(dir, 5, 5, { t }, saveAfterMs = 1000)
        s.register(id(1), key); s.write(id(1), "a", bytes(10)); s.write(id(1), "b", bytes(20))
        // Wo die Datei hin soll, liegt ein Ordner mit Inhalt: Das Umbenennen scheitert.
        val block = File(File(dir, id(1)), "a.bin").apply { mkdirs() }; File(block, "x").writeText("x")
        s.flush()
        assertEquals(20, File(File(dir, id(1)), "b.bin").length()); assertEquals(10, s.read(id(1), "a")!!.size)
        block.deleteRecursively(); s.flush()
        assertEquals(10, File(File(dir, id(1)), "a.bin").length())
    }

    /** Sonst wartete ein Gerät auf eine Änderung, die längst da ist. */
    @Test
    fun `a household that comes back never repeats an old revision`() {
        val s = Store(java.nio.file.Files.createTempDirectory("pelmut-rev").toFile(), 5, 5); val h = "a".repeat(12)
        repeat(3) { s.write(h, "g", ByteArray(it + 1)) }
        val known = s.list(h).revision
        s.delete(h, "g")
        repeat(3) { s.write(h, "neu", ByteArray(it + 1)); assertTrue(s.list(h).revision != known) }
    }

    /** Was niemand teilt, liegt nur herum. Partys bleiben bis zu ihrem Ende, sie werden lange im Voraus angelegt. */
    @Test
    fun `lonely households leave after a month but parties stay`() {
        var t = 1_000_000_000_000L; val day = 86_400_000L; val key = "0".repeat(64)
        val s = Store(java.nio.file.Files.createTempDirectory("pelmut-allein").toFile(), 9, 5, { t })
        val (alone, pair, party, used) = listOf("a", "b", "c", "d").map { it.repeat(12) }
        listOf(alone, pair, used).forEach { s.register(it, key) }; s.register(party, key, until = t + 200 * day)
        listOf(alone, pair, party, used).forEach { s.write(it, "g1", ByteArray(3)) }; s.write(pair, "g2", ByteArray(3))
        t += 29 * day; s.write(used, "g1", ByteArray(4)); assertEquals(0, s.prune(180 * day, aloneMs = 30 * day))
        t += 2 * day; assertEquals(1, s.prune(180 * day, aloneMs = 30 * day))
        assertEquals(null, s.accessOf(alone)); assertEquals(listOf(2, 1, 1), listOf(pair, party, used).map { s.list(it).entries.size })
        // Kommt das Gerät wieder, meldet es sich einfach neu an.
        s.register(alone, key); s.write(alone, "g1", ByteArray(3)); assertEquals(1, s.list(alone).entries.size)
        // Auch nach 180 Tagen bleibt eine Party, die erst noch stattfindet.
        t += 155 * day; s.prune(180 * day, aloneMs = 30 * day); assertEquals(1, s.list(party).entries.size); assertEquals(null, s.accessOf(pair))
        t += 20 * day; s.prune(180 * day, aloneMs = 30 * day); assertEquals(null, s.accessOf(party))
    }
}
