package app.pelmut.server

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Spricht mit dem Server, wie die App es tut. Zusammen mit der App prüft ihn außerdem deren eigener Test. */
class PelmutServerTest {
    private val password = "ein-gutes-passwort"
    private val servers = mutableListOf<PelmutServer>()
    private val http = HttpClient.newHttpClient()
    private val home = "0123456789ab"

    private fun server(open: Boolean = false, maxBytes: Int = 1000) =
        PelmutServer(Store(Files.createTempDirectory("pelmut").toFile(), 5, 2), Auth(password), 0, "9.9.9", maxBytes, guard = if (open) Guard() else null).also { servers += it; it.start() }

    @AfterTest fun stop() = servers.forEach { it.stop() }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private fun PelmutServer.ask(method: String, path: String, body: ByteArray = ByteArray(0), secret: String = password, time: Long = System.currentTimeMillis() / 1000): HttpResponse<ByteArray> {
        val hash = hex(sha(body))
        val key = SecretKeySpec(sha("pelmut-server-v1:$secret".toByteArray()), "HmacSHA256")
        val auth = hex(Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("$method\n$path\n$time\n$hash".toByteArray()))
        val r = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).method(method, HttpRequest.BodyPublishers.ofByteArray(body))
            .header("X-Pelmut-Time", "$time").header("X-Pelmut-Hash", hash).header("X-Pelmut-Auth", auth).build()
        return http.send(r, HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun PelmutServer.health() = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port/v1/health")).build(), HttpResponse.BodyHandlers.ofString())

    @Test
    fun saysWhatItCan() {
        val closed = server().health()
        assertEquals("""{"app":"pelmut-server","version":"9.9.9","api":1,"features":["guests","dissolve","party-devices"]}""", closed.body())
        assertEquals("9.9.9", closed.headers().firstValue("X-Pelmut-Server").get())
        assertEquals("guests dissolve party-devices open party-dates", server(open = true).health().headers().firstValue("X-Pelmut-Features").get())
    }

    /** Daran erkennen es Apps, die es schon vor 1.3.0 gab. */
    @Test
    fun olderAppsFindTheirHeaders() {
        val h = server().health().headers()
        assertEquals("1", h.firstValue("X-Pelmut-Guests").get()); assertEquals("1", h.firstValue("X-Pelmut-Dissolve").get())
    }

    @Test
    fun keepsAndReturnsWhatDevicesLeave() {
        val s = server(); val data = byteArrayOf(1, 2, 3)
        assertEquals(200, s.ask("PUT", "/v1/households/$home/devices/a", data).statusCode())
        assertContentEquals(data, s.ask("GET", "/v1/households/$home/devices/a").body())
        assertTrue("\"id\":\"a\"" in s.ask("GET", "/v1/households/$home/devices").body().decodeToString())
        assertEquals(200, s.ask("DELETE", "/v1/households/$home/devices/a").statusCode())
        assertEquals(404, s.ask("GET", "/v1/households/$home/devices/a").statusCode())
    }

    @Test
    fun strangersStayOutside() {
        val s = server(); val path = "/v1/households/$home/devices"
        assertEquals(401, s.ask("GET", path, secret = "geraten-und-falsch").statusCode())
        assertEquals(401, s.ask("GET", path, time = 1_000_000).statusCode())
        assertEquals(403, s.ask("PUT", "/v1/households/$home/access", ByteArray(64) { 'a'.code.toByte() }).statusCode())
    }

    @Test
    fun limitsHold() {
        val s = server(maxBytes = 10)
        assertEquals(413, s.ask("PUT", "/v1/households/$home/devices/a", ByteArray(11)).statusCode())
        for (d in listOf("a", "b")) assertEquals(200, s.ask("PUT", "/v1/households/$home/devices/$d", ByteArray(5)).statusCode())
        assertEquals(507, s.ask("PUT", "/v1/households/$home/devices/c", ByteArray(5)).statusCode())
    }

    /** Stände kommen in Blöcken an und gehen in Blöcken hinaus. Auch genau an der Grenze darf nichts fehlen. */
    @Test
    fun largeStatesSurviveUnchanged() {
        val s = server(maxBytes = 200_000)
        for (size in listOf(0, 1, 32_767, 32_768, 32_769, 65_536, 200_000)) {
            val data = ByteArray(size) { (it * 31).toByte() }
            assertEquals(200, s.ask("PUT", "/v1/households/$home/devices/a", data).statusCode(), "$size")
            assertContentEquals(data, s.ask("GET", "/v1/households/$home/devices/a").body(), "$size")
        }
        assertEquals(413, s.ask("PUT", "/v1/households/$home/devices/a", ByteArray(200_001)).statusCode())
    }

    /** Geräte mit schlechtem Netz halten niemanden auf, und ein Haushalt allein kann den Server nicht belegen. */
    @Test
    fun slowDevicesDoNotStopTheOthers() {
        val s = server(maxBytes = 1_000_000)
        val path = "/v1/households/$home/devices/a"; val time = System.currentTimeMillis() / 1000; val hash = hex(sha(ByteArray(500_000)))
        val key = SecretKeySpec(sha("pelmut-server-v1:$password".toByteArray()), "HmacSHA256")
        val auth = hex(Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("PUT\n$path\n$time\n$hash".toByteArray()))
        val slow = List(80) {
            java.net.Socket("127.0.0.1", s.port).apply { getOutputStream().run { write("PUT $path HTTP/1.1\r\nHost: x\r\nContent-Length: 500000\r\nX-Pelmut-Time: $time\r\nX-Pelmut-Hash: $hash\r\nX-Pelmut-Auth: $auth\r\n\r\nab".toByteArray()); flush() } }
        }
        try {
            Thread.sleep(500); val before = System.nanoTime()
            assertEquals(200, s.health().statusCode())
            assertEquals(200, s.ask("PUT", "/v1/households/ba9876543210/devices/x", ByteArray(9)).statusCode())
            assertTrue(System.nanoTime() - before < 2_000_000_000L, "Andere müssen warten")
        } finally { slow.forEach { it.close() } }
    }

    /** Hinter einem IPv6-Anschluss stecken oft Hunderte Netze. */
    @Test
    fun oneConnectionCannotRegisterWithoutEnd() {
        val g = Guard(newPerDay = 2)
        assertEquals(listOf(true, true, false), List(3) { g.mayRegister("2001:db8:1:1::$it") })
        assertEquals(20 - 2, (2..200).count { g.mayRegister("2001:db8:1:${it.toString(16)}::1") })
        assertTrue(g.mayRegister("2001:db8:2:1::1"), "Ein anderer Anschluss")
        assertEquals(listOf(true, true, false), List(3) { g.mayRegister("192.0.2.7") })
    }

    /** Abholen geht ohne Anmeldung, ablegen und zurückziehen nur mit. */
    @Test
    fun guestsPickUpTheirInvitation() {
        val dir = Files.createTempDirectory("pelmut").toFile(); val store = Store(java.io.File(dir, "h"), 5, 2)
        val s = PelmutServer(store, Auth(password), 0, "9.9.9", 1000, guard = Guard(), invites = Invites(java.io.File(dir, "i"), store)).also { servers += it; it.start() }
        val ticket = "0f".repeat(16); val put = "/v1/households/$home/invites/$ticket?until=${System.currentTimeMillis() / 1000 + 3600}"
        fun pick(t: String = ticket) = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${s.port}/v1/invites/$t")).build(), HttpResponse.BodyHandlers.ofByteArray())
        assertTrue("invites" in s.health().body())
        assertEquals(404, s.ask("PUT", put, byteArrayOf(5)).statusCode()); s.ask("PUT", "/v1/households/$home/devices/a", ByteArray(3))
        assertEquals(401, s.ask("PUT", put, byteArrayOf(5), secret = "geraten-und-falsch").statusCode()); assertEquals(404, pick().statusCode())
        assertEquals(200, s.ask("PUT", put, byteArrayOf(5)).statusCode()); assertContentEquals(byteArrayOf(5), pick().body())
        assertEquals(413, s.ask("PUT", put, ByteArray(5000)).statusCode()); assertEquals(400, s.ask("PUT", put.substringBefore('?'), byteArrayOf(5)).statusCode())
        assertEquals(401, s.ask("DELETE", put.substringBefore('?'), secret = "geraten-und-falsch").statusCode()); assertEquals(200, pick().statusCode())
        assertEquals(200, s.ask("DELETE", "/v1/households/$home/invites").statusCode()); assertEquals(404, pick().statusCode())
        repeat(40) { pick("1".repeat(32)) }; assertEquals(429, pick("1".repeat(32)).statusCode(), "Durchprobieren wird gebremst")
    }
}
