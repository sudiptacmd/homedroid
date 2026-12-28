package dev.homedroid

import java.io.File
import java.util.Base64

/**
 * A private key kept in a file, encrypted at rest with the same envelope as [SecretStore]:
 * "<file>.enc" holds "hd1:…". A plaintext [file] left by an older version is encrypted on first
 * read and deleted. If the keystore doesn't work on this phone, the key stays in plaintext (as
 * before) rather than being lost.
 */
class SealedFile(
    private val file: File,
    private val sealer: SecretEnvelope.Sealer = SecretStore.sealer,
    private val warn: (String) -> Unit = SecretStore::warnUnencrypted,
) {
    private val sealed = File(file.path + ".enc")

    fun exists() = sealed.exists() || file.exists()

    /** The key, or null if there is none or it can't be decrypted any more (the keystore was reset). */
    fun read(): ByteArray? {
        if (sealed.exists()) {
            val value = SecretEnvelope.open(sealer, sealed.readText().trim())
            if (value != null) {
                if (file.exists()) wipe(file)
                return Base64.getDecoder().decode(value)
            }
            warn("could not decrypt ${file.name}")
        }
        if (!file.exists()) return null
        val plain = file.readBytes()
        write(plain)
        return plain
    }

    /** Stores [bytes] encrypted, or in plaintext without a working keystore. */
    fun write(bytes: ByteArray) {
        val value = Base64.getEncoder().encodeToString(bytes)
        val envelope = try {
            SecretEnvelope.seal(sealer, value).takeIf { SecretEnvelope.open(sealer, it) == value }
                ?: run { warn("keystore round trip failed"); null }
        } catch (e: Exception) {
            warn("keystore unavailable: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        if (envelope != null && writeDurably(sealed, envelope.toByteArray(Charsets.US_ASCII))) {
            ownerOnly(sealed)
            if (file.exists()) wipe(file)
        } else {
            writeDurably(file, bytes)
            ownerOnly(file)
            sealed.delete()
        }
    }

    fun delete() { sealed.delete(); if (file.exists()) wipe(file) }

    private companion object {
        fun ownerOnly(f: File) { f.setReadable(false, false); f.setReadable(true, true); f.setWritable(false, false); f.setWritable(true, true) }

        /** Overwrites a plaintext key before deleting it (best effort: flash may keep old blocks). */
        fun wipe(f: File) {
            val size = f.length().toInt() // before opening: opening for writing empties the file
            runCatching { java.io.FileOutputStream(f).use { it.write(ByteArray(size)); it.fd.sync() } }
            f.delete()
        }
    }
}
