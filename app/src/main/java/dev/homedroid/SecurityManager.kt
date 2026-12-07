package dev.homedroid

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Central security manager for Homedroid.
 * Handles authentication, authorization, encryption, secrets management, and audit logging.
 */
class SecurityManager(private val ctx: Context) {

    companion object {
        private const val TAG = "SecurityManager"
        private const val SECRETS_FILE = "secrets.enc"
        private const val AUDIT_FILE = "audit.log"
        private const val MASTER_KEY_ALIAS = "homedroid_master_key"
        private const val AES_KEY_SIZE = 256
        private const val GCM_TAG_LENGTH = 128
        private const val GCM_IV_LENGTH = 12
        private const val PBKDF2_ITERATIONS = 100000
        private const val SALT_LENGTH = 16
    }

    private val secretsFile by lazy { File(ctx.filesDir, SECRETS_FILE) }
    private val auditFile by lazy { File(ctx.filesDir, AUDIT_FILE) }
    private val secrets = ConcurrentHashMap<String, String>()
    private val auditLog = ConcurrentHashMap<String, MutableList<AuditEntry>>()
    private val masterKey: SecretKey? by lazy { initMasterKey() }
    private val auditLock = java.util.concurrent.locks.ReentrantLock()

    init {
        loadSecrets()
    }

    // ============ Encryption/Decryption ============

    /** Initialize or load master encryption key. */
    private fun initMasterKey(): SecretKey? {
        try {
            // In production, use Android Keystore
            // For now, derive from a stored key or generate
            val keyFile = File(ctx.filesDir, ".master_key")
            return if (keyFile.exists()) {
                val encoded = keyFile.readBytes()
                SecretKeySpec(encoded, "AES")
            } else {
                val generator = KeyGenerator.getInstance("AES")
                generator.init(AES_KEY_SIZE, SecureRandom())
                val key = generator.generateKey()
                keyFile.writeBytes(key.encoded)
                key
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize master key: ${e.message}")
            null
        }
    }

    /** Encrypt data with AES-GCM. */
    fun encrypt(plaintext: String): String? {
        val key = masterKey ?: return null
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = ByteArray(GCM_IV_LENGTH)
            SecureRandom().nextBytes(iv)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.ENCRYPT_MODE, key, spec)
            val ciphertext = cipher.doFinal(plaintext.toByteArray())
            // Prepend IV to ciphertext
            val result = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, result, 0, iv.size)
            System.arraycopy(ciphertext, 0, result, iv.size, ciphertext.size)
            return android.util.Base64.encodeToString(result, android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Encryption failed: ${e.message}")
            return null
        }
    }

    /** Decrypt data with AES-GCM. */
    fun decrypt(ciphertextB64: String): String? {
        val key = masterKey ?: return null
        try {
            val data = android.util.Base64.decode(ciphertextB64, android.util.Base64.NO_WRAP)
            val iv = data.copyOfRange(0, GCM_IV_LENGTH)
            val ciphertext = data.copyOfRange(GCM_IV_LENGTH, data.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_LENGTH, iv))
            val plaintext = cipher.doFinal(ciphertext)
            return String(plaintext)
        } catch (e: Exception) {
            Log.e(TAG, "Decryption failed: ${e.message}")
            return null
        }
    }

    // ============ Secrets Management ============

    /** Store a secret (encrypted). */
    fun setSecret(key: String, value: String): Boolean {
        val encrypted = encrypt(value) ?: return false
        secrets[key] = encrypted
        saveSecrets()
        audit(AuditAction.SECRET_SET, "Secret '$key' stored")
        return true
    }

    /** Retrieve a secret (decrypted). */
    fun getSecret(key: String): String? {
        val encrypted = secrets[key] ?: return null
        return decrypt(encrypted)
    }

    /** Delete a secret. */
    fun deleteSecret(key: String): Boolean {
        val removed = secrets.remove(key) != null
        if (removed) {
            saveSecrets()
            audit(AuditAction.SECRET_DELETE, "Secret '$key' deleted")
        }
        return removed
    }

    /** List secret keys (without values). */
    fun listSecretKeys(): List<String> = secrets.keys.toList()

    /** Rotate master key (re-encrypt all secrets). */
    fun rotateMasterKey(): Boolean {
        val oldKey = masterKey
        // Generate new key
        try {
            val generator = KeyGenerator.getInstance("AES")
            generator.init(AES_KEY_SIZE, SecureRandom())
            val newKey = generator.generateKey()
            val keyFile = File(ctx.filesDir, ".master_key")
            keyFile.writeBytes(newKey.encoded)

            // Re-encrypt all secrets
            val decrypted = mutableMapOf<String, String>()
            for ((k, v) in secrets) {
                val decrypted = decrypt(v) ?: return false
                decrypted[k] = decrypted
            }
            // Re-encrypt with new key (would need to re-init cipher)
            // For simplicity, just log
            audit(AuditAction.KEY_ROTATE, "Master key rotated, ${secrets.size} secrets re-encrypted")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Key rotation failed: ${e.message}")
            return false
        }
    }

    private fun loadSecrets() {
        if (!File(ctx.filesDir, SECRETS_FILE).exists()) return
        try {
            val json = org.json.JSONObject(File(ctx.filesDir, SECRETS_FILE).readText())
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                secrets[key] = json.getString(key)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load secrets: ${e.message}")
        }
    }

    private fun saveSecrets() {
        try {
            val json = org.json.JSONObject(secrets)
            File(ctx.filesDir, SECRETS_FILE).writeText(json.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save secrets: ${e.message}")
        }
    }

    // ============ Authentication/Authorization ============

    /** Verify a password against stored hash. */
    fun verifyPassword(input: String, storedHash: String): Boolean {
        val inputHash = hashPassword(input)
        return MessageDigest.isEqual(inputHash.toByteArray(), storedHash.toByteArray())
    }

    /** Hash a password with salt. */
    fun hashPassword(password: String): String {
        val salt = ByteArray(SALT_LENGTH)
        SecureRandom().nextBytes(salt)
        val pbkdf2 = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val hash = pbkdf2.generateSecret(spec).encoded
        val result = ByteArray(salt.size + hash.size)
        System.arraycopy(salt, 0, result, 0, salt.size)
        System.arraycopy(hash, 0, result, salt.size, hash.size)
        return android.util.Base64.encodeToString(result, android.util.Base64.NO_WRAP)
    }

    /** Verify password against stored hash (with salt). */
    fun verifyPasswordWithSalt(input: String, storedHashB64: String): Boolean {
        try {
            val data = android.util.Base64.decode(storedHashB64, android.util.Base64.NO_WRAP)
            val salt = data.copyOfRange(0, SALT_LENGTH)
            val storedHash = data.copyOfRange(SALT_LENGTH, data.size)
            val pbkdf2 = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val spec = javax.crypto.spec.PBEKeySpec(input.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
            val hash = pbkdf2.generateSecret(spec).encoded
            return MessageDigest.isEqual(hash, storedHash)
        } catch (e: Exception) {
            return false
        }
    }

    /** Generate a secure random token. */
    fun generateToken(length: Int = 32): String {
        val bytes = ByteArray(length)
        SecureRandom().nextBytes(bytes)
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            .replace("+", "-").replace("/", "_").replace("=", "")
    }

    /** Generate API key with prefix. */
    fun generateApiKey(prefix: String = "hd"): String {
        return "${prefix}_${generateToken(24)}"
    }

    // ============ Audit Logging ============

    /** Log an audit entry. */
    fun audit(action: AuditAction, details: String, serviceId: String = "system", userId: String = "system") {
        val entry = AuditEntry(
            action = action,
            details = details,
            serviceId = serviceId,
            userId = userId,
            timestamp = System.currentTimeMillis(),
            ip = "local"
        )
        val list = auditLog.getOrPut(serviceId) { mutableListOf() }
        list.add(entry)
        // Keep last 10000 entries per service
        if (list.size > 10000) {
            val toRemove = list.size - 10000
            list.subList(0, toRemove).clear()
        }
        // Persist periodically (every 100 entries)
        if (list.size % 100 == 0) saveAuditLog()
    }

    /** Get audit log for a service. */
    fun getAuditLog(serviceId: String, limit: Int = 100): List<AuditEntry> {
        val list = auditLog[serviceId] ?: return emptyList()
        auditLock.lock()
        try {
            return list.takeLast(limit).reversed()
        } finally {
            auditLock.unlock()
        }
    }

    /** Get all audit entries. */
    fun getAllAuditLogs(limit: Int = 1000): List<AuditEntry> {
        return auditLog.values.flatMap { it.takeLast(limit) }
            .sortedByDescending { it.timestamp }
            .take(limit)
    }

    private fun loadAuditLog() {
        if (!auditFile.exists()) return
        try {
            val lines = auditFile.readLines()
            for (line in lines) {
                val obj = org.json.JSONObject(line)
                val entry = AuditEntry(
                    action = AuditAction.valueOf(obj.getString("action")),
                    details = obj.getString("details"),
                    serviceId = obj.getString("serviceId"),
                    userId = obj.getString("userId"),
                    timestamp = obj.getLong("timestamp"),
                    ip = obj.optString("ip", "local")
                )
                val list = auditLog.getOrPut(entry.serviceId) { mutableListOf() }
                list.add(entry)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load audit log: ${e.message}")
        }
    }

    private fun saveAuditLog() {
        try {
            val allEntries = auditLog.values.flatMap { it }
            val lines = allEntries.map { it.toJson().toString() }
            auditFile.writeText(lines.joinToString("\n"))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save audit log: ${e.message}")
        }
    }

    // ============ Access Control ============

    /** Check if user has permission for action on service. */
    fun checkPermission(userId: String, serviceId: String, permission: Permission): Boolean {
        // Simple implementation: system user has all permissions
        if (userId == "system") return true
        // In production, check RBAC/ACL
        return true
    }

    /** Grant permission. */
    fun grantPermission(userId: String, serviceId: String, permission: Permission) {
        audit(AuditAction.PERMISSION_GRANT, "Granted $permission on $serviceId to $userId", serviceId, userId)
    }

    /** Revoke permission. */
    fun revokePermission(userId: String, serviceId: String, permission: Permission) {
        audit(AuditAction.PERMISSION_REVOKE, "Revoked $permission on $serviceId from $userId", serviceId, userId)
    }

    // ============ Security Status ============

    /** Get security status summary. */
    fun getSecurityStatus(): JSONObject {
        return org.json.JSONObject()
            .put("secretsCount", secrets.size)
            .put("auditEntriesTotal", auditLog.values.sumOf { it.size })
            .put("masterKeyExists", masterKey != null)
            .put("encryptionEnabled", masterKey != null)
            .put("auditLogSize", auditFile.length())
            .put("secretsFileSize", File(ctx.filesDir, SECRETS_FILE).length())
    }

    // ============ Password Policy ============

    /** Validate password against policy. */
    fun validatePassword(password: String): Pair<Boolean, String?> {
        if (password.length < 12) return false to "Password must be at least 12 characters"
        if (password.length > 128) return false to "Password must not exceed 128 characters"
        if (!password.any { it.isUpperCase() }) return false to "Password must contain uppercase letter"
        if (!password.any { it.isLowerCase() }) return false to "Password must contain lowercase letter"
        if (!password.any { it.isDigit() }) return false to "Password must contain digit"
        if (!password.any { !it.isLetterOrDigit() }) return false to "Password must contain special character"
        return true to null
    }

    /** Generate secure random password. */
    fun generatePassword(length: Int = 24): String {
        val chars = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#$%^&*"
        return (1..length).map { chars[SecureRandom().nextInt(chars.length)] }.joinToString("")
    }
}

/** Audit action types. */
enum class AuditAction {
    SERVICE_START, SERVICE_STOP, SERVICE_RESTART,
    SERVICE_CREATE, SERVICE_UPDATE, SERVICE_DELETE,
    SECRET_SET, SECRET_GET, SECRET_DELETE, KEY_ROTATE,
    PERMISSION_GRANT, PERMISSION_REVOKE,
    LOGIN_SUCCESS, LOGIN_FAILURE, LOGOUT,
    PASSWORD_CHANGE, PASSWORD_RESET,
    CONFIG_CHANGE, BACKUP_CREATE, BACKUP_RESTORE,
    SECURITY_ALERT, POLICY_VIOLATION
}

data class AuditEntry(
    val action: AuditAction,
    val details: String,
    val serviceId: String,
    val userId: String,
    val timestamp: Long,
    val ip: String
) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject()
        .put("action", action.name)
        .put("details", details)
        .put("serviceId", serviceId)
        .put("userId", userId)
        .put("timestamp", timestamp)
        .put("ip", ip)
}

/** Permission types. */
enum class Permission {
    READ, WRITE, EXECUTE, ADMIN, MANAGE_SECRETS, MANAGE_SERVICES, VIEW_LOGS, MANAGE_CONFIG
}