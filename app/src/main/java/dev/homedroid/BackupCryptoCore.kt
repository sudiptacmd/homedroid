package dev.homedroid

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streaming authenticated encryption envelope for module backups (`HDENC1\n`). Zero Android imports.
 *
 * Format:
 * - Header (60 bytes):
 *   - magic: `HDENC1\n` (7 bytes ASCII)
 *   - version: `1` (1 byte)
 *   - pbkdf2Iterations: big-endian int (4 bytes)
 *   - chunkSize: big-endian int (4 bytes)
 *   - salt: random salt (32 bytes)
 *   - baseNonce: random base nonce (12 bytes)
 * - Repeating chunk frames (at least one; an empty stream has one final 0-byte frame):
 *   - isFinal: `0` or `1` (1 byte)
 *   - plainLen: big-endian int (4 bytes)
 *   - ciphertextAndTag: `plainLen + 16` bytes (AES-256-GCM, 128-bit tag)
 *
 * Each chunk derives its 12-byte IV by XORing the lower 8 bytes of `baseNonce` with the 64-bit
 * chunk index, and binds the full header, chunk index, final-chunk flag, and plaintext length in
 * the GCM AAD so truncation, reordering, header tampering, or trailing bytes fail authentication.
 */
object BackupCryptoCore {
    val MAGIC: ByteArray = "HDENC1\n".toByteArray(Charsets.US_ASCII)
    const val VERSION: Int = 1
    const val DEFAULT_ITERATIONS: Int = 210_000
    const val MIN_ITERATIONS: Int = 1_000
    const val MAX_ITERATIONS: Int = 5_000_000
    const val DEFAULT_CHUNK_SIZE: Int = 1 shl 20
    const val MIN_CHUNK_SIZE: Int = 1024
    const val MAX_CHUNK_SIZE: Int = 16 shl 20
    const val SALT_BYTES: Int = 32
    const val BASE_NONCE_BYTES: Int = 12
    const val TAG_BYTES: Int = 16
    const val TAG_BITS: Int = TAG_BYTES * 8
    const val HEADER_BYTES: Int = 7 + 1 + 4 + 4 + SALT_BYTES + BASE_NONCE_BYTES
    const val MIN_PASSPHRASE_LENGTH: Int = 8
    const val MAX_PASSPHRASE_LENGTH: Int = 512

    private val random = SecureRandom()

    /** Error message for an unusable passphrase, or null when valid. Never trims whitespace. */
    fun validatePassphrase(passphrase: String): String? = when {
        passphrase.isEmpty() || passphrase.isBlank() -> "Enter an encryption passphrase (at least $MIN_PASSPHRASE_LENGTH characters)"
        '\u0000' in passphrase -> "Passphrase cannot contain NUL characters"
        passphrase.length < MIN_PASSPHRASE_LENGTH -> "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters"
        passphrase.length > MAX_PASSPHRASE_LENGTH -> "Passphrase must be at most $MAX_PASSPHRASE_LENGTH characters"
        else -> null
    }

    /** True when [header] starts with the `HDENC1\n` magic bytes. */
    fun isEncrypted(header: ByteArray): Boolean {
        if (header.size < MAGIC.size) return false
        for (i in MAGIC.indices) if (header[i] != MAGIC[i]) return false
        return true
    }

    /** True when [file] exists, is readable, and starts with `HDENC1\n`. */
    fun isEncrypted(file: File): Boolean {
        if (!file.isFile) return false
        return try {
            val head = ByteArray(MAGIC.size)
            val read = FileInputStream(file).use { it.read(head) }
            read == MAGIC.size && isEncrypted(head)
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Encrypts [input] into [output] using [passphrase] and returns the total bytes written
     * (header + framed chunks). Does not close [input] or [output].
     */
    fun encrypt(
        input: InputStream,
        output: OutputStream,
        passphrase: String,
        iterations: Int = DEFAULT_ITERATIONS,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
    ): Long {
        validatePassphrase(passphrase)?.let { throw IllegalArgumentException(it) }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Invalid PBKDF2 iteration count: $iterations" }
        require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) { "Invalid chunk size: $chunkSize" }

        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val baseNonce = ByteArray(BASE_NONCE_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(MAGIC)
            .put(VERSION.toByte())
            .putInt(iterations)
            .putInt(chunkSize)
            .put(salt)
            .put(baseNonce)
            .array()

        val keyBytes = deriveKey(passphrase, salt, iterations)
        try {
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val out = DataOutputStream(output.buffered(1 shl 16))
            out.write(header)
            var written = header.size.toLong()

            // Read up to chunkSize + 1 bytes so we always know whether another byte follows.
            val buf = ByteArray(chunkSize + 1)
            var filled = 0
            var chunkIndex = 0L

            while (true) {
                while (filled < buf.size) {
                    val n = input.read(buf, filled, buf.size - filled)
                    if (n < 0) break
                    filled += n
                }
                val isFinal = filled <= chunkSize
                val plainLen = if (isFinal) filled else chunkSize
                val iv = chunkIv(baseNonce, chunkIndex)
                val aad = chunkAad(header, chunkIndex, if (isFinal) 1 else 0, plainLen)
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(aad)
                val ct = cipher.doFinal(buf, 0, plainLen)

                out.writeByte(if (isFinal) 1 else 0)
                out.writeInt(plainLen)
                out.write(ct)
                written += 5L + ct.size

                if (isFinal) break
                buf[0] = buf[chunkSize]
                filled = 1
                chunkIndex++
            }
            out.flush()
            return written
        } finally {
            keyBytes.fill(0)
        }
    }

    /**
     * Streams data produced by [writer] directly through [encrypt] into [output] without writing
     * plaintext to disk. Exceptions from either side abort the pipe cleanly and are rethrown.
     */
    fun encryptFrom(
        passphrase: String,
        output: OutputStream,
        iterations: Int = DEFAULT_ITERATIONS,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        writer: (OutputStream) -> Unit,
    ): Long {
        validatePassphrase(passphrase)?.let { throw IllegalArgumentException(it) }
        val pipeIn = PipedInputStream(1 shl 16)
        val pipeOut = PipedOutputStream(pipeIn)
        val writeError = AtomicReference<Throwable?>(null)
        val t = Thread({
            try {
                pipeOut.use { writer(it) }
            } catch (e: Throwable) {
                writeError.set(e)
                runCatching { pipeOut.close() }
            }
        }, "hd-backup-encrypt-writer")
        t.start()
        var readError: Throwable? = null
        val bytes = try {
            pipeIn.use { encrypt(it, output, passphrase, iterations, chunkSize) }
        } catch (e: Throwable) {
            readError = e
            runCatching { pipeIn.close() }
            0L
        } finally {
            t.join()
        }
        val wErr = writeError.get()
        if (wErr != null && readError == null) throw wErr
        if (readError != null) {
            if (wErr != null && wErr !== readError) readError.addSuppressed(wErr)
            throw readError
        }
        return bytes
    }

    /**
     * Decrypts an `HDENC1\n` stream from [input] into [output] using [passphrase] and returns the
     * total plaintext bytes written. Fails on wrong passphrase, tampering, truncation, or trailing
     * data. Does not close [input] or [output].
     */
    fun decrypt(input: InputStream, output: OutputStream, passphrase: String): Long {
        if (passphrase.isEmpty()) throw IOException("Enter the decryption passphrase for this backup")
        val data = DataInputStream(input.buffered(1 shl 16))
        val header = ByteArray(HEADER_BYTES)
        try {
            data.readFully(header)
        } catch (_: EOFException) {
            throw IOException("Encrypted backup is truncated")
        }
        if (!isEncrypted(header)) throw IOException("Not an encrypted Homedroid backup")

        val bb = ByteBuffer.wrap(header)
        bb.position(MAGIC.size)
        val version = bb.get().toInt() and 0xFF
        if (version != VERSION) throw IOException("Unsupported encrypted backup version: $version")
        val iterations = bb.int
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw IOException("Invalid encrypted backup header (iterations)")
        val chunkSize = bb.int
        if (chunkSize !in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) throw IOException("Invalid encrypted backup header (chunk size)")
        val salt = ByteArray(SALT_BYTES).also { bb.get(it) }
        val baseNonce = ByteArray(BASE_NONCE_BYTES).also { bb.get(it) }

        val keyBytes = deriveKey(passphrase, salt, iterations)
        try {
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val out = output.buffered(1 shl 16)
            var totalPlain = 0L
            var chunkIndex = 0L
            while (true) {
                val isFinalByte = data.read()
                if (isFinalByte < 0) throw IOException("Encrypted backup is truncated")
                if (isFinalByte != 0 && isFinalByte != 1) throw IOException("Corrupted encrypted backup frame")
                val plainLen = try {
                    data.readInt()
                } catch (_: EOFException) {
                    throw IOException("Encrypted backup is truncated")
                }
                if (plainLen < 0 || plainLen > chunkSize) throw IOException("Corrupted encrypted backup chunk length")
                if (plainLen == 0 && isFinalByte == 0) throw IOException("Corrupted encrypted backup empty chunk")
                val ct = ByteArray(plainLen + TAG_BYTES)
                try {
                    data.readFully(ct)
                } catch (_: EOFException) {
                    throw IOException("Encrypted backup is truncated")
                }

                val iv = chunkIv(baseNonce, chunkIndex)
                val aad = chunkAad(header, chunkIndex, isFinalByte, plainLen)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(aad)
                val plain = try {
                    cipher.doFinal(ct)
                } catch (_: AEADBadTagException) {
                    throw IOException("Wrong passphrase or backup file is corrupted")
                }
                if (plain.size != plainLen) throw IOException("Corrupted encrypted backup chunk size")
                out.write(plain)
                totalPlain += plain.size

                if (isFinalByte == 1) {
                    if (data.read() != -1) throw IOException("Unexpected trailing data in encrypted backup")
                    break
                }
                chunkIndex++
            }
            out.flush()
            return totalPlain
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun chunkIv(baseNonce: ByteArray, chunkIndex: Long): ByteArray {
        val iv = baseNonce.copyOf()
        for (i in 0 until 8) {
            val shift = (7 - i) * 8
            iv[4 + i] = (iv[4 + i].toInt() xor ((chunkIndex ushr shift) and 0xFFL).toInt()).toByte()
        }
        return iv
    }

    private fun chunkAad(header: ByteArray, chunkIndex: Long, isFinal: Int, plainLen: Int): ByteArray =
        ByteBuffer.allocate(header.size + 8 + 1 + 4)
            .put(header)
            .putLong(chunkIndex)
            .put(isFinal.toByte())
            .putInt(plainLen)
            .array()
}
