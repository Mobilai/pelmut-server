package app.pelmut.server

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Prüft Anfragen. Das Serverpasswort selbst wird nie übertragen: Jede Anfrage trägt eine Prüfsumme über Methode,
 * Pfad, Uhrzeit und Inhalt, die nur berechnen kann, wer das Passwort kennt.
 * Gegenstück in der App: ServerClient.
 */
class Auth(password: String, private val now: () -> Long = System::currentTimeMillis) {
    private val key = keyOf(password)
    private val guestKey = SecretKeySpec(sha256("pelmut-server-guest-v1:$password"), "HmacSHA256")

    enum class Result { OK, WRONG_CLOCK, DENIED }

    /**
     * [household] aus der Adresse: Dessen Gastpasswort gilt auch, aber nur dort. [own] ist der Schlüssel, mit dem sich
     * der Haushalt selbst angemeldet hat, siehe [Store.register].
     */
    fun check(method: String, path: String, time: String?, bodyHash: String?, signature: String?, household: String? = null, own: String? = null): Result {
        val t = time?.toLongOrNull() ?: return Result.DENIED
        if (bodyHash == null || signature == null) return Result.DENIED
        fun fits(k: SecretKeySpec) = MessageDigest.isEqual(sign(method, path, time, bodyHash, k).toByteArray(), signature.toByteArray())
        if (!(own != null && fits(raw(own))) && !fits(key) && (household == null || !fits(keyOf(guestPassword(household))))) return Result.DENIED
        // Erst nach der Prüfsumme: Fremde erfahren nichts über die Uhr.
        return if (abs(now() / 1000 - t) > MAX_SKEW_SECONDS) Result.WRONG_CLOCK else Result.OK
    }

    /** Prüft eine Anmeldung: Wer [own] schickt, muss die Anfrage auch damit berechnet haben. */
    fun checkRegistration(path: String, time: String?, bodyHash: String?, signature: String?, own: String): Result {
        val t = time?.toLongOrNull() ?: return Result.DENIED
        if (bodyHash == null || signature == null) return Result.DENIED
        if (!MessageDigest.isEqual(sign("PUT", path, time, bodyHash, raw(own)).toByteArray(), signature.toByteArray())) return Result.DENIED
        return if (abs(now() / 1000 - t) > MAX_SKEW_SECONDS) Result.WRONG_CLOCK else Result.OK
    }

    /**
     * Zugang für genau einen Haushalt. Wird aus dem Serverpasswort berechnet statt gespeichert, die App kann es deshalb
     * selbst ausrechnen (guestPassword in HouseholdManager.kt). Ein neues Serverpasswort macht alle Gastpasswörter ungültig.
     */
    fun guestPassword(household: String): String = "gast-" + hex(Mac.getInstance("HmacSHA256").apply { init(guestKey) }.doFinal(household.toByteArray())).take(32)

    fun sign(method: String, path: String, time: String, bodyHash: String, with: SecretKeySpec = key): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(with) }
        return hex(mac.doFinal("$method\n$path\n$time\n$bodyHash".toByteArray()))
    }

    companion object {
        const val MAX_SKEW_SECONDS = 600L
        fun hash(body: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(body))
        val OWN_KEY = Regex("[0-9a-f]{64}")
        private fun raw(hex: String) = SecretKeySpec(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, "HmacSHA256")
        private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        private fun keyOf(password: String) = SecretKeySpec(sha256("pelmut-server-v1:$password"), "HmacSHA256")
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
