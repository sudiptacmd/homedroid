package dev.homedroid

import java.security.NoSuchAlgorithmException
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * PBKDF2 with HMAC-SHA256, for the app lock's PIN and the viewer password. Android's own
 * PBKDF2WithHmacSHA256 only arrived in Android 8 (API 26), so on Android 7 the same bytes are
 * derived here from HmacSHA256; hashes stay valid across an Android upgrade.
 */
object Pbkdf2Core {
    private const val HASH_BYTES = 32

    /** A 256-bit key from [password] (as UTF-8). */
    fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray = try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, HASH_BYTES * 8)).encoded
    } catch (_: NoSuchAlgorithmException) {
        fromHmac(password, salt, iterations)
    }

    /** RFC 8018 section 5.2 for a key of exactly one hash block. */
    internal fun fromHmac(password: String, salt: ByteArray, iterations: Int): ByteArray {
        require(salt.isNotEmpty() && iterations > 0) { "salt and iterations are required" }
        // SecretKeySpec refuses an empty key; HMAC pads keys with zeros, so one zero byte is the same key.
        val key = password.toByteArray(Charsets.UTF_8).let { if (it.isEmpty()) ByteArray(1) else it }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out
    }
}
