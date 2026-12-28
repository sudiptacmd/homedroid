package dev.homedroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** The keystore's AES-GCM with an in-memory key, for tests. */
class TestSealer : SecretEnvelope.Sealer {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    override fun encrypt(plain: ByteArray): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        return iv to Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }.doFinal(plain)
    }
    override fun decrypt(iv: ByteArray, sealed: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }.doFinal(sealed)
}

/** A keystore that doesn't work on this phone. */
private object BrokenSealer : SecretEnvelope.Sealer {
    override fun encrypt(plain: ByteArray): Pair<ByteArray, ByteArray> = throw java.security.KeyStoreException("no keystore")
    override fun decrypt(iv: ByteArray, sealed: ByteArray): ByteArray = throw java.security.KeyStoreException("no keystore")
}

class SealedFileTest {
    @get:Rule val tmp = TemporaryFolder()
    private val warnings = mutableListOf<String>()
    private val key = ByteArray(138) { (it * 7 + 3).toByte() } // stands in for a PKCS#8 key

    private fun contains(f: File, bytes: ByteArray) = f.exists() && String(f.readBytes(), Charsets.ISO_8859_1).contains(String(bytes, Charsets.ISO_8859_1))

    @Test fun storedEncryptedAndReadBack() {
        val sealer = TestSealer()
        val f = File(tmp.root, "server.pk8")
        SealedFile(f, sealer, warnings::add).write(key)
        assertFalse("no plaintext file", f.exists())
        val enc = File(tmp.root, "server.pk8.enc")
        assertTrue(enc.readText().startsWith("hd1:"))
        assertFalse(contains(enc, key))
        assertArrayEquals(key, SealedFile(f, sealer, warnings::add).read())
        assertTrue(warnings.isEmpty())
    }

    @Test fun aPlaintextKeyFromAnOlderVersionIsEncryptedAndOverwritten() {
        val sealer = TestSealer()
        val f = File(tmp.root, "key.pk8").apply { writeBytes(key) }
        assertArrayEquals(key, SealedFile(f, sealer, warnings::add).read())
        assertFalse("plaintext gone after the first read", f.exists())
        assertTrue(File(tmp.root, "key.pk8.enc").exists())
        assertArrayEquals(key, SealedFile(f, sealer, warnings::add).read())
    }

    @Test fun withoutAKeystoreTheKeyStaysInPlaintextRatherThanBeingLost() {
        val f = File(tmp.root, "server.pk8")
        SealedFile(f, BrokenSealer, warnings::add).write(key)
        assertArrayEquals(key, f.readBytes())
        assertArrayEquals(key, SealedFile(f, BrokenSealer, warnings::add).read())
        // Each read tries to encrypt it again, in case the keystore works now (SecretStore logs once).
        assertTrue(warnings.toString(), warnings.isNotEmpty() && warnings.all { it.startsWith("keystore unavailable") })
    }

    @Test fun aKeyTheKeystoreCanNoLongerOpenReadsAsMissing() {
        val f = File(tmp.root, "server.pk8")
        SealedFile(f, TestSealer(), warnings::add).write(key)
        val other = SealedFile(f, TestSealer(), warnings::add) // the keystore was reset
        assertTrue(other.exists())
        assertNull(other.read())
        assertEquals(listOf("could not decrypt server.pk8"), warnings)
    }

    @Test fun clusterIdentityKeepsItsKeyEncryptedAndStable() {
        val sealer = TestSealer()
        val dir = tmp.newFolder("cluster")
        val keyFile = { SealedFile(File(dir, "key.pk8"), sealer, warnings::add) }
        val a = ClusterIdentity.load(dir, keyFile())
        assertFalse(File(dir, "key.pk8").exists())
        assertFalse(contains(File(dir, "key.pk8.enc"), a.key.encoded))
        assertEquals(a.fingerprint, ClusterIdentity.load(dir, keyFile()).fingerprint)
        // An identity from before this change: its plaintext key is taken over, same fingerprint.
        val old = tmp.newFolder("old")
        val first = ClusterIdentity.load(old, SealedFile(File(old, "key.pk8"), BrokenSealer) {})
        assertTrue(File(old, "key.pk8").exists())
        val migrated = ClusterIdentity.load(old, SealedFile(File(old, "key.pk8"), sealer, warnings::add))
        assertEquals(first.fingerprint, migrated.fingerprint)
        assertFalse(File(old, "key.pk8").exists())
    }
}
