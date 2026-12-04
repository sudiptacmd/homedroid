package dev.homedroid

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Local file status inspection and authenticated loopback setup for apps with an [AuthSetupSpec].
 * Never logs or echoes user-supplied credentials.
 */
object AppAuth {
    data class SetupResult(
        val status: Int,
        val body: JSONObject,
    )

    private data class HttpReply(
        val code: Int,
        val body: String,
    )

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val DEFAULT_PROMOTE_TIMEOUT_MS = 10_000L
    private const val DEFAULT_POLL_INTERVAL_MS = 200L

    private val setupLock = Any()

    /** Resolves the persistent data subfolder configured by [app]'s `authSetup`. */
    fun configDir(apps: Apps, app: AppDef): File? =
        app.authSetup?.dataDir?.takeIf { it.isNotEmpty() }?.let { File(apps.dataDir(app), it) }

    /**
     * Reads [app]'s local database / bootstrap marker without network I/O or `proot` spawns.
     * Returns null when [app] has no `authSetup` or already has an admin account configured.
     */
    fun statusFor(apps: Apps, app: AppDef): AppAuthCore.LoginSetupStatus? {
        val dir = configDir(apps, app) ?: return null
        return statusFor(dir, app, ::readAudiobookshelfRootUser)
    }

    /** Testable seam for [statusFor] accepting an explicit [configDir] and root-user reader. */
    fun statusFor(
        configDir: File,
        app: AppDef,
        dbHasRootUser: (File) -> Boolean?,
    ): AppAuthCore.LoginSetupStatus? {
        val spec = app.authSetup ?: return null
        if (spec.kind != AppAuthCore.KIND_AUDIOBOOKSHELF) return null
        val dbFile = File(configDir, AppAuthCore.AUDIOBOOKSHELF_DB)
        val dbExists = try {
            dbFile.isFile
        } catch (_: SecurityException) {
            false
        }
        val state = readState(configDir)
        return AppAuthCore.status(dbExists, state) { dbHasRootUser(dbFile) }
    }

    /**
     * Returns true when [app] does not require first-run setup or already has an admin account.
     * Missing or uninitialized databases fail closed (return false) for proxy gating.
     */
    fun isLoginConfigured(apps: Apps, app: AppDef): Boolean {
        val spec = app.authSetup ?: return true
        val dir = configDir(apps, app) ?: return spec.kind != AppAuthCore.KIND_AUDIOBOOKSHELF
        return isLoginConfigured(dir, app, ::readAudiobookshelfRootUser)
    }

    /** Testable seam for [isLoginConfigured]. */
    fun isLoginConfigured(
        configDir: File,
        app: AppDef,
        dbHasRootUser: (File) -> Boolean?,
    ): Boolean {
        if (app.authSetup == null) return true
        return statusFor(configDir, app, dbHasRootUser) == null
    }

    /** Creates the initial admin account for [app] over loopback. */
    fun setupLogin(
        apps: Apps,
        app: AppDef,
        username: String,
        password: String,
        confirmPassword: String?,
        onRestartFallback: () -> Unit = {},
    ): SetupResult {
        val dir = configDir(apps, app)
            ?: return error(400, "${app.name} does not support dashboard login setup")
        return setupAudiobookshelfLogin(
            configDir = dir,
            app = app,
            username = username,
            password = password,
            confirmPassword = confirmPassword,
            onRestartFallback = onRestartFallback,
        )
    }

    /**
     * Executes the authenticated loopback `/init` handoff against Audiobookshelf, triggers
     * immediate LAN promotion, and waits until the LAN-bound listener is serving `/status`.
     */
    fun setupAudiobookshelfLogin(
        configDir: File,
        app: AppDef,
        username: String,
        password: String,
        confirmPassword: String?,
        host: String = "127.0.0.1",
        port: Int = app.port,
        promoteTimeoutMs: Long = DEFAULT_PROMOTE_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        onRestartFallback: () -> Unit = {},
    ): SetupResult {
        if (app.authSetup?.kind != AppAuthCore.KIND_AUDIOBOOKSHELF) {
            return error(400, "${app.name} does not support dashboard login setup")
        }
        AppAuthCore.validateCredentials(username, password, confirmPassword)?.let {
            return error(400, it)
        }

        synchronized(setupLock) {
            val base = "http://$host:$port"
            val initialReply = try {
                request("GET", "$base/status")
            } catch (_: IOException) {
                return error(503, "Couldn't reach ${app.name}; wait until it is running and try again")
            }
            if (initialReply.code !in 200..299) {
                return error(503, "Couldn't reach ${app.name} (HTTP ${initialReply.code})")
            }
            val initialStatus = AppAuthCore.parseAudiobookshelfStatus(initialReply.body)
                ?: return error(502, "Received an unexpected response from ${app.name}")
            if (initialStatus.isInit) {
                return error(409, "${app.name} login is already configured")
            }

            val payload = AppAuthCore.buildAudiobookshelfInitPayload(username, password).toString()
            val initReply = try {
                request("POST", "$base/init", payload)
            } catch (_: IOException) {
                return error(503, "Couldn't reach ${app.name} to create the admin account")
            }

            if (initReply.code in 400..499) {
                return error(400, AppAuthCore.sanitizeError(initReply.body) ?: "${app.name} rejected the login settings")
            }
            if (initReply.code !in 200..299) {
                val recheck = runCatching { request("GET", "$base/status") }.getOrNull()
                    ?.takeIf { it.code in 200..299 }
                    ?.let { AppAuthCore.parseAudiobookshelfStatus(it.body) }
                if (recheck?.isInit == true) {
                    return error(409, "${app.name} login is already configured")
                }
                return error(
                    502,
                    AppAuthCore.sanitizeError(initReply.body)
                        ?: "${app.name} couldn't save login settings (HTTP ${initReply.code})",
                )
            }

            // Signal the bootstrap helper to skip any local browser-reload grace delay.
            try {
                configDir.mkdirs()
                File(configDir, AppAuthCore.PROMOTE_FILE).writeText("1\n")
            } catch (_: IOException) {
            }

            val deadlineNs = System.nanoTime() + promoteTimeoutMs.coerceAtLeast(0L) * 1_000_000L
            val sleepMs = pollIntervalMs.coerceAtLeast(10L)

            var configured = readState(configDir) == AppAuthCore.STATE_CONFIGURED
            while (!configured && System.nanoTime() < deadlineNs) {
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                configured = readState(configDir) == AppAuthCore.STATE_CONFIGURED
            }

            var ready = false
            if (!configured) {
                onRestartFallback()
            } else {
                while (true) {
                    val status = runCatching { request("GET", "$base/status") }.getOrNull()
                        ?.takeIf { it.code in 200..299 }
                        ?.let { AppAuthCore.parseAudiobookshelfStatus(it.body) }
                    if (status?.isInit == true) {
                        ready = true
                        break
                    }
                    if (System.nanoTime() >= deadlineNs) break
                    try {
                        Thread.sleep(sleepMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }

            return SetupResult(
                status = 200,
                body = JSONObject()
                    .put("ok", true)
                    .put("configured", configured)
                    .put("exposedToLan", ready)
                    .put("ready", ready),
            )
        }
    }

    private fun readState(configDir: File): String? {
        val file = File(configDir, AppAuthCore.STATE_FILE)
        return try {
            if (!file.isFile) null else file.readText().trim().lowercase().ifEmpty { null }
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Reads Audiobookshelf's `absdatabase.sqlite` directly in read-only mode to check whether a
     * `root` user row already exists. Android SQLite classes stay scoped inside this function so
     * JVM unit tests can exercise [AppAuth] without Android stubs.
     */
    private fun readAudiobookshelfRootUser(dbFile: File): Boolean? {
        if (!dbFile.isFile) return false
        val header = ByteArray(100)
        val read = try {
            dbFile.inputStream().use { it.read(header) }
        } catch (_: IOException) {
            return null
        }
        if (read < 100 || !DbFiles.isSqlite(header)) return false
        return try {
            val noDeleteHandler = DatabaseErrorHandler { }
            SQLiteDatabase.openDatabase(
                dbFile.path,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                noDeleteHandler,
            ).use { db ->
                db.rawQuery("SELECT 1 FROM users WHERE type = 'root' LIMIT 1", null).use { cursor ->
                    cursor.moveToFirst()
                }
            }
        } catch (e: SQLiteException) {
            if (e.message?.contains("no such table", ignoreCase = true) == true) false else null
        } catch (_: Exception) {
            null
        }
    }

    private fun request(method: String, url: String, jsonBody: String? = null): HttpReply {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Connection", "close")
            setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                val bytes = jsonBody.toByteArray(Charsets.UTF_8)
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpReply(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun error(status: Int, message: String) =
        SetupResult(status, JSONObject().put("error", message))
}
