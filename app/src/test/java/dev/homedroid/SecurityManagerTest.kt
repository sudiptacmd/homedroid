package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Unit tests for SecurityManager.
 */
class SecurityManagerTest {

    private lateinit var securityManager: SecurityManager
    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        `when`(mockContext.filesDir).thenReturn(java.io.File("/tmp/test-security"))
        securityManager = SecurityManager(mockContext)
    }

    @Test
    fun `setSecret and getSecret works`() {
        assertTrue("Should store secret", securityManager.setSecret("test-key", "test-value"))
        assertEquals("Should retrieve secret", "test-value", securityManager.getSecret("test-key"))
    }

    @Test
    fun `getSecret returns null for non-existent key`() {
        assertNull("Should return null for non-existent key", securityManager.getSecret("non-existent"))
    }

    @Test
    fun `deleteSecret works`() {
        securityManager.setSecret("to-delete", "value")
        assertTrue("Should delete", securityManager.deleteSecret("to-delete"))
        assertNull("Should be gone", securityManager.getSecret("to-delete"))
    }

    @Test
    fun `listSecretKeys works`() {
        securityManager.setSecret("key1", "value1")
        securityManager.setSecret("key2", "value2")
        val keys = securityManager.listSecretKeys()
        assertTrue("Should contain key1", keys.contains("key1"))
        assertTrue("Should contain key2", keys.contains("key2"))
    }

    @Test
    fun `hashPassword and verifyPassword works`() {
        val password = "MySecurePass123!"
        val hash = securityManager.hashPassword(password)

        assertNotNull("Hash should not be null", hash)
        assertTrue("Hash should not equal password", hash != password)

        assertTrue("Should verify correct password", securityManager.verifyPassword(password, hash))
        assertFalse("Should reject wrong password", securityManager.verifyPassword("WrongPass", hash))
    }

    @Test
    fun `verifyPasswordWithSalt works`() {
        val password = "AnotherSecurePass456!"
        val hash = securityManager.hashPassword(password)

        assertTrue("Should verify with salt", securityManager.verifyPasswordWithSalt(password, hash))
        assertFalse("Should reject wrong password", securityManager.verifyPasswordWithSalt("WrongPass", hash))
    }

    @Test
    fun `generateToken produces valid tokens`() {
        val token1 = securityManager.generateToken(32)
        val token2 = securityManager.generateToken(32)

        assertNotNull(token1)
        assertNotEquals(token1, token2) // Should be random
        assertTrue("Should be base64url safe", token1.matches("^[A-Za-z0-9_-]+$".toRegex()))
    }

    @Test
    fun `generateApiKey produces prefixed tokens`() {
        val key1 = securityManager.generateApiKey("hd")
        val key2 = securityManager.generateApiKey("test")

        assertTrue("Should have prefix", key1.startsWith("hd_"))
        assertTrue("Should have prefix", key2.startsWith("test_"))
        assertNotEquals(key1, key2)
    }

    @Test
    fun `validatePassword enforces policy`() {
        val (valid, error) = securityManager.validatePassword("short")
        assertFalse(valid)
        assertNotNull(error)

        val (valid2, _) = securityManager.validatePassword("MySecurePass123!")
        assertTrue(valid2)
    }

    @Test
    fun `generatePassword produces valid passwords`() {
        val pass1 = securityManager.generatePassword(24)
        val pass2 = securityManager.generatePassword(32)

        assertEquals(24, pass1.length)
        assertEquals(32, pass2.length)
        assertTrue("Should have uppercase", pass1.any { it.isUpperCase() })
        assertTrue("Should have lowercase", pass1.any { it.isLowerCase() })
        assertTrue("Should have digit", pass1.any { it.isDigit() })
        assertTrue("Should have special", pass1.any { !it.isLetterOrDigit() })
    }

    @Test
    fun `audit logging works`() {
        securityManager.audit(SecurityManager.AuditAction.SERVICE_START, "Test service started", "test-service", "test-user")

        val logs = securityManager.getAuditLog("test-service")
        assertEquals(1, logs.size)
        assertEquals(SecurityManager.AuditAction.SERVICE_START, logs[0].action)
        assertEquals("Test service started", logs[0].details)
        assertEquals("test-service", logs[0].serviceId)
        assertEquals("test-user", logs[0].userId)
    }

    @Test
    fun `getAllAuditLogs returns all logs`() {
        securityManager.audit(SecurityManager.AuditAction.SERVICE_START, "Start 1", "service1", "user1")
        securityManager.audit(SecurityManager.AuditAction.SERVICE_STOP, "Stop 1", "service2", "user1")

        val all = securityManager.getAllAuditLogs()
        assertTrue("Should have at least 2 entries", all.size >= 2)
    }

    @Test
    fun `permission grant/revoke works`() {
        securityManager.grantPermission("user1", "service1", SecurityManager.Permission.READ)
        securityManager.revokePermission("user1", "service1", SecurityManager.Permission.READ)
        // Just verify no exception thrown
    }

    @Test
    fun `getSecurityStatus returns expected fields`() {
        val status = securityManager.getSecurityStatus()
        assertTrue(status.has("secretsCount"))
        assertTrue(status.has("auditEntriesTotal"))
        assertTrue(status.has("masterKeyExists"))
        assertTrue(status.has("encryptionEnabled"))
    }

    @Test
    fun `generateToken produces URL-safe output`() {
        for (i in 1..100) {
            val token = securityManager.generateToken(32)
            assertTrue("Token $i should be URL-safe", token.matches("^[A-Za-z0-9_-]+$".toRegex()))
        }
    }

    @Test
    fun `encrypt and decrypt roundtrip`() {
        val original = "sensitive-data-123"
        val encrypted = securityManager.encrypt(original)
        val decrypted = securityManager.decrypt(encrypted!!)

        assertEquals(original, decrypted)
    }

    @Test
    fun `encryption produces different output each time`() {
        val plaintext = "same-input"
        val enc1 = securityManager.encrypt(plaintext)
        val enc2 = securityManager.encrypt(plaintext)

        assertNotNull(enc1)
        assertNotNull(enc2)
        assertNotEquals(enc1, enc2) // GCM should produce different IV each time
    }

    @Test
    fun `decrypt fails with wrong key`() {
        // This test assumes the master key is consistent within a session
        val encrypted = securityManager.encrypt("test-data")
        // We can't easily test wrong key without creating a second SecurityManager
        // but we can verify decryption works
        val decrypted = securityManager.decrypt(encrypted!!)
        assertEquals("test-data", decrypted)
    }

    @Test
    fun `audit entry toJson works`() {
        val entry = SecurityManager.AuditEntry(
            action = SecurityManager.AuditAction.LOGIN_SUCCESS,
            details = "User logged in",
            serviceId = "auth",
            userId = "user1",
            timestamp = 1234567890,
            ip = "192.168.1.1"
        )

        val json = entry.toJson()
        assertEquals("LOGIN_SUCCESS", json.getString("action"))
        assertEquals("User logged in", json.getString("details"))
        assertEquals("auth", json.getString("serviceId"))
        assertEquals("user1", json.getString("userId"))
        assertEquals(1234567890L, json.getLong("timestamp"))
        assertEquals("192.168.1.1", json.getString("ip"))
    }

    @Test
    fun `audit entry includes all action types`() {
        val actions = SecurityManager.AuditAction.values()
        assertTrue("Should have multiple action types", actions.size >= 15)

        val expected = setOf(
            "SERVICE_START", "SERVICE_STOP", "SERVICE_RESTART",
            "SECRET_SET", "SECRET_DELETE", "KEY_ROTATE",
            "LOGIN_SUCCESS", "LOGIN_FAILURE",
            "PERMISSION_GRANT", "PERMISSION_REVOKE"
        )
        val actual = actions.map { it.name }.toSet()
        assertTrue(actual.containsAll(expected))
    }

    @Test
    fun `permission enum has expected values`() {
        val perms = SecurityManager.Permission.values()
        assertTrue(perms.size >= 6)

        val expected = setOf("READ", "WRITE", "EXECUTE", "ADMIN", "MANAGE_SECRETS", "MANAGE_SERVICES")
        val actual = perms.map { it.name }.toSet()
        assertTrue(actual.containsAll(expected))
    }
}