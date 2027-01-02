package app.pelmut.server

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvitesTest {
    private val dir: File = Files.createTempDirectory("pelmut-invites").toFile()
    private var t = 1_800_000_000_000L
    private val day = 86_400_000L
    private val key = "1".repeat(64)
    private val home = "a".repeat(12); private val party = "b".repeat(12)
    private fun ticket(n: Int) = "%032x".format(n)
    private val store = Store(File(dir, "households"), 9, 5, { t }).also { it.register(home, key); it.register(party, key, until = t + 100 * day); it.write(home, "g", ByteArray(3)) }
    private fun invites() = Invites(File(dir, "invites"), store) { t }
    private val data = byteArrayOf(9, 10, 13, 10, 0)

    @Test
    fun `an invitation can be picked up until it runs out, also after a restart`() {
        val i = invites()
        assertEquals(Invites.Put.OK, i.put(home, ticket(1), t + 7 * day, data)); assertContentEquals(data, i.take(ticket(1))); assertContentEquals(data, invites().take(ticket(1)))
        t += 7 * day + 1; assertNull(i.take(ticket(1))); i.prune(); assertTrue(File(dir, "invites").list()!!.isEmpty()); assertNull(invites().take(ticket(1)))
    }

    @Test
    fun `only a week, for a party until it is over`() {
        val i = invites()
        assertEquals(Invites.Put.DATE, i.put(home, ticket(1), t + 8 * day, data)); assertEquals(Invites.Put.DATE, i.put(home, ticket(1), t - 1, data))
        assertEquals(Invites.Put.OK, i.put(party, ticket(2), t + 100 * day, data)); assertEquals(Invites.Put.DATE, i.put(party, ticket(3), t + 101 * day, data))
        assertEquals(Invites.Put.UNKNOWN, i.put("c".repeat(12), ticket(4), t + day, data)); assertEquals(Invites.Put.SIZE, i.put(home, ticket(5), t + day, ByteArray(5000)))
    }

    @Test
    fun `it can be withdrawn, and nobody replaces the one of another household`() {
        val i = invites(); (1..10).forEach { assertEquals(Invites.Put.OK, i.put(home, ticket(it), t + day, data)) }
        assertEquals(Invites.Put.FULL, i.put(home, ticket(11), t + day, data)); assertEquals(Invites.Put.OK, i.put(home, ticket(10), t + 2 * day, data))
        assertEquals(Invites.Put.UNKNOWN, i.put(party, ticket(1), t + day, ByteArray(1)))
        i.revoke(party, ticket(1)); assertNotNull(i.take(ticket(1))); i.revoke(home, ticket(1)); assertNull(i.take(ticket(1)))
        i.revoke(home); assertNull(i.take(ticket(2))); assertTrue(File(dir, "invites").list()!!.isEmpty())
    }

    /** Darum geht es: Eine tote Gruppe lässt sich mit einem alten Link nicht wiederbeleben. */
    @Test
    fun `a household that is gone takes its invitations along`() {
        val i = invites(); i.put(home, ticket(1), t + day, data); i.put(party, ticket(2), t + day, data)
        store.erase(home); store.register(home, key); store.write(home, "g", ByteArray(3)); assertNull(i.take(ticket(1)), "Neu angemeldet, aber die alte Einladung gilt nicht mehr")
        i.put(home, ticket(3), t + day, data); store.delete(home, "g"); store.register(home, key); assertNull(i.take(ticket(3)))
        assertNotNull(i.take(ticket(2)))
    }
}
