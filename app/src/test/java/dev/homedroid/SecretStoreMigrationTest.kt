package dev.homedroid

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** How the AI settings move to encrypted storage: plaintext values from older versions are sealed on first read. */
class SecretStoreMigrationTest {
    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = HashMap<String, Any?>(); val removed = HashSet<String>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value; removed.remove(key) }
            override fun remove(key: String) = apply { removed.add(key); pending.remove(key) }
            override fun putStringSet(key: String, values: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = this
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { removed.forEach { map.remove(it) }; map.putAll(pending) }
        }
    }

    private class JceSealer : SecretEnvelope.Sealer {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun encrypt(plain: ByteArray): Pair<ByteArray, ByteArray> {
            val iv = ByteArray(12).also(SecureRandom()::nextBytes)
            return iv to Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }.doFinal(plain)
        }
        override fun decrypt(iv: ByteArray, sealed: ByteArray): ByteArray =
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }.doFinal(sealed)
    }

    @Test fun plaintextAiKeysAndProvidersAreSealedOnFirstRead() {
        val prefs = MemoryPrefs()
        val providers = """[{"id":"p1","type":"openai","apiKey":"sk-live-secret"}]"""
        prefs.map["key"] = "hd-plain"
        prefs.map["local_key"] = "hd-local"
        prefs.map["providers"] = providers
        val store = SecretStore(prefs, JceSealer())
        assertEquals("hd-plain", store.get("key"))
        assertEquals("hd-local", store.get("local_key"))
        assertEquals(providers, store.get("providers"))
        for (name in listOf("key", "local_key", "providers")) {
            assertFalse("$name plaintext removed", prefs.map.containsKey(name))
            assertTrue("$name sealed", (prefs.map["$name.enc"] as String).startsWith(SecretEnvelope.PREFIX))
        }
        assertFalse(prefs.map.values.joinToString().contains("sk-live-secret"))
        // Reads and writes now go through the sealed copy.
        store.put("key", "hd-new")
        assertEquals("hd-new", store.get("key"))
        assertFalse(prefs.map.containsKey("key"))
    }

    @Test fun hasChecksPresenceWithoutDecrypting() {
        val prefs = MemoryPrefs()
        val failOnDecrypt = object : SecretEnvelope.Sealer {
            val inner = JceSealer()
            override fun encrypt(plain: ByteArray) = inner.encrypt(plain)
            override fun decrypt(iv: ByteArray, sealed: ByteArray): ByteArray = throw AssertionError("has() must not decrypt")
        }
        val store = SecretStore(prefs, failOnDecrypt)
        assertFalse(store.has("missing"))
        prefs.map["enc_key.enc"] = SecretEnvelope.PREFIX + "opaque-ciphertext"
        assertTrue(store.has("enc_key"))
        prefs.map["plain_key"] = "value"
        assertTrue(store.has("plain_key"))
        prefs.map["empty_key"] = ""
        assertFalse(store.has("empty_key"))
    }
}
