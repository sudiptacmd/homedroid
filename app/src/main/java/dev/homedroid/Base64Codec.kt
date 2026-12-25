package dev.homedroid

import java.io.ByteArrayOutputStream

/**
 * Base64 as java.util.Base64 provides it on Java 8, without java.util.Base64: that class
 * only arrived in Android 8 (API 26). Standard alphabet, no line breaks, and a lenient
 * decoder (whitespace and other punctuation are ignored) for MIME-encoded headers.
 */
object Base64Codec {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun encode(bytes: ByteArray, padding: Boolean = true, urlSafe: Boolean = false): String {
        val alphabet = if (urlSafe) URL_ALPHABET else ALPHABET
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < bytes.size) {
            val n = ((bytes[i].toInt() and 0xff) shl 16) or ((bytes[i + 1].toInt() and 0xff) shl 8) or (bytes[i + 2].toInt() and 0xff)
            out.append(alphabet[n shr 18 and 0x3f]).append(alphabet[n shr 12 and 0x3f])
                .append(alphabet[n shr 6 and 0x3f]).append(alphabet[n and 0x3f])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val n = (bytes[i].toInt() and 0xff) shl 16
                out.append(alphabet[n shr 18 and 0x3f]).append(alphabet[n shr 12 and 0x3f])
                if (padding) out.append("==")
            }
            2 -> {
                val n = ((bytes[i].toInt() and 0xff) shl 16) or ((bytes[i + 1].toInt() and 0xff) shl 8)
                out.append(alphabet[n shr 18 and 0x3f]).append(alphabet[n shr 12 and 0x3f]).append(alphabet[n shr 6 and 0x3f])
                if (padding) out.append('=')
            }
        }
        return out.toString()
    }

    /** URL-safe alphabet, no padding, as `Base64.getUrlEncoder().withoutPadding()` produces. */
    fun encodeUrl(bytes: ByteArray): String = encode(bytes, padding = false, urlSafe = true)

    /**
     * Bytes of [text], rejecting anything that is not Base64 as java.util.Base64's basic
     * decoder accepts it: a final group may be unpadded and 2 or 3 characters long, padding
     * belongs only at the end, and whitespace is an error.
     */
    fun decodeStrict(text: String): ByteArray {
        val n = text.length
        require(n % 4 != 1) { "invalid base64 length" }
        var padding = 0
        for (i in text.indices) {
            val c = text[i]
            if (c == '=') {
                require(n % 4 == 0 && i >= 2 && i >= n - 2 && padding < 2) { "invalid base64 padding" }
                padding++
            } else {
                require(c in ALPHABET && padding == 0) { "invalid base64 character" }
            }
        }
        return decode(text)
    }

    /** Bytes of [text]; characters outside the alphabet are skipped and the first "=" ends the data. */
    fun decode(text: String): ByteArray {
        val out = ByteArrayOutputStream(text.length * 3 / 4)
        var buffer = 0
        var bits = 0
        for (c in text) {
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                '=' -> break
                else -> continue
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write(buffer shr bits and 0xff)
            }
        }
        return out.toByteArray()
    }
}
