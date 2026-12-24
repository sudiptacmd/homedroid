package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One process of a multi-service app. It runs in the pulled [image] (a key of
 * [AppDef.images]) or, without one, in Alpine. [run] replaces the image's own command;
 * [args] are appended to it. [binds] map "@data/<dir>" (kept in files/appdata/<app>/<dir>),
 * "@storage" (the app's data location), or "@helpers" (Homedroid helper scripts) onto guest
 * paths. Env values may use {{secret}}, a random per-app password.
 */
class ServiceDef(
    val name: String,
    val image: String?,
    val run: List<String>?,
    val args: List<String>,
    val env: Map<String, String>,
    val binds: List<Pair<String, String>>,
    val sysvipc: Boolean,
)

/** Declarative first-run login protection/setup driver for an app, e.g. "audiobookshelf". */
class AuthSetupSpec(
    val kind: String,
    val dataDir: String = "",
)
/**
 * A login gate in front of the app (see [AppGate]): the app listens on 127.0.0.1:[internalPort]
 * and Homedroid on the app's own port, letting through requests with a dashboard session and
 * those under [open] (paths the app must serve to anyone).
 * [appAuth]: the app checks every request with its own login (Home Assistant), so everything but
 * [closed] passes, and a device can use the app with an app account alone, never holding the
 * dashboard password (see [GateCore.decide]). [credentials]: request headers carrying the app's
 * own API key or login, which pass for the app to check. [rewriteHost]: see [AppGate].
 */
class GateSpec(
    val internalPort: Int,
    val open: List<String> = emptyList(),
    val appAuth: Boolean = false,
    val closed: List<String> = emptyList(),
    val credentials: List<String> = emptyList(),
    val rewriteHost: Boolean = false,
)

/** How an app's updates are detected: "apk", "oci", "stamp", "pypi", or "manual". */
class UpdateSpec(
    val kind: String,
    val packages: List<String> = emptyList(),
    val file: String? = null,
    val target: String? = null,
    val source: String? = null,
    val packageName: String? = null,
    val venv: String? = null,
)

/**
 * An installable app from assets/apps.json. Scripts and [run] execute inside Alpine.
 * [storagePath] is the directory in Alpine holding the app's bulk data, which the user can move
 * to another volume; it is described to them as [storageLabel].
 */
class AppDef(
    val id: String,
    val name: String,
    val description: String,
    val port: Int,
    val size: String,
    val install: String,
    val uninstall: String,
    /** Paths in Alpine with the app's settings and database, wiped by "clear data". */
    val data: List<String>,
    val run: List<String>,
    val env: Map<String, String>,
    val storagePath: String?,
    val storageLabel: String?,
    /** Apps with the same value share one data folder, e.g. Jellyfin and qBittorrent. */
    val storageShared: String?,
    /** A log line worth surfacing (like a generated password): regex plus text with $1. */
    val noticePattern: Regex?,
    val noticeText: String?,
    /** Container images to pull, by key, for [services]. */
    val images: Map<String, String>,
    /** Processes to run; empty means one process: [run] in Alpine. */
    val services: List<ServiceDef>,
    /** Registry architectures the app supports; empty means all. */
    val arches: List<String>,
    val update: UpdateSpec = UpdateSpec(if (images.isNotEmpty()) "oci" else "manual"),
    /** Whether the app can be opened directly via http://<host>:<port>. */
    val openable: Boolean = true,
    val authSetup: AuthSetupSpec? = null,
    /** Connection credentials for services without their own web UI. */
    val connection: ModuleConnection? = null,
    /** The first-run wizard makes the first visitor the admin: show a dismissible "finish setup" notice. */
    val setupNotice: Boolean = false,
    /** Values read from files into `{name}` in [noticeText]: a generated login shown without being logged. */
    val noticeFields: List<NoticeField> = emptyList(),
    /** Modules this one starts after: it waits for their [port] (see [StartOrderCore]). */
    val after: List<String> = emptyList(),
    /** Homedroid's login in front of the app's web page; null when the app is reached directly. */
    val gate: GateSpec? = null,
) {
    /** Supervisor names of this app's processes. */
    val serviceNames get() = if (services.isEmpty()) listOf(id) else services.map { "$id-${it.name}" }

    /** Settings key and folder name for this app's data location. */
    val storageKey get() = storageShared ?: id
    val storageFolder get() = storageShared ?: name
}

/** The app directory: what can be installed, and what is. */
class Apps(ctx: Context, private val paths: Paths) {
    val catalog: List<AppDef> = ctx.assets.open("apps.json").bufferedReader().use { parse(it.readText()) }

    private val dir = File(paths.root, "apps").also { it.mkdirs() }

    /** Where [app]'s image [key] is unpacked. */
    fun imageDir(app: AppDef, key: String) = File(paths.root, "images/${app.id}-$key")

    /** Persistent data of [app] that lives outside Alpine and its images. */
    fun dataDir(app: AppDef) = File(paths.root, "appdata/${app.id}")

    /** A random password for [app], created on first use. */
    fun secret(app: AppDef): String {
        val f = File(dataDir(app).also { it.mkdirs() }, ".secret")
        if (!f.exists()) {
            val rnd = java.security.SecureRandom()
            val alphabet = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            f.writeText((1..24).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString(""))
        }
        return f.readText().trim()
    }

    /** The folder with [app]'s library (media, photos), wherever the user put it; null if it has none. */
    fun libraryDir(app: AppDef, cfg: Config, alpine: Alpine): File? {
        val path = app.storagePath ?: return null
        return cfg.storageDir(app)?.let(::File)
            ?: if (app.services.isEmpty()) File(alpine.root, path.trimStart('/')) else File(dataDir(app), "storage")
    }

    /**
     * What moves with [app] to another phone: its settings and database folders and, with
     * [library], its library. The parts are named by position, so both phones must run the same
     * catalog (the cluster requires the same Homedroid version).
     */
    fun archiveRoots(app: AppDef, cfg: Config, alpine: Alpine, library: Boolean): List<AppArchive.Root> {
        val lib = libraryDir(app, cfg, alpine)
        return buildList {
            app.data.forEachIndexed { i, p -> add(AppArchive.Root("data$i", File(alpine.root, p.trim('/')), lib)) }
            add(AppArchive.Root("appdata", dataDir(app), lib))
            if (library && lib != null) add(AppArchive.Root("library", lib))
        }
    }

    /** Other installed apps using the same library as [app]. */
    fun sharing(app: AppDef) = installed().filter { it.id != app.id && app.storageShared != null && it.storageKey == app.storageKey }

    fun isInstalled(app: AppDef) = File(dir, app.id).exists()

    fun installed() = catalog.filter(::isInstalled)

    /** The app's notice with its login read from the files it keeps (never from its log); null if none or not generated yet. */
    fun fileNotice(app: AppDef, alpineRoot: File, mask: Boolean = false): String? {
        val text = app.noticeText ?: return null
        if (app.noticeFields.isEmpty()) return null
        return NoticeCore.render(text, app.noticeFields, mask) { SecretFileCore.read(alpineRoot, dataDir(app), it.path, it.pattern) }
    }

    fun markInstalled(app: AppDef, on: Boolean) {
        val marker = File(dir, app.id)
        if (on) marker.writeText("") else marker.delete()
    }

    companion object {
        fun parse(json: String): List<AppDef> {
            val arr = JSONArray(json)
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val images = o.optJSONObject("images")?.toMap().orEmpty()
                AppDef(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    description = o.getString("description"),
                    port = o.getInt("port"),
                    size = o.optString("size"),
                    install = o.getString("install"),
                    uninstall = o.optString("uninstall", "true"),
                    data = o.optJSONArray("data")?.strings().orEmpty(),
                    run = o.getJSONArray("run").let { a -> (0 until a.length()).map(a::getString) },
                    env = o.optJSONObject("env")?.toMap().orEmpty(),
                    storagePath = o.optJSONObject("storage")?.getString("path"),
                    storageLabel = o.optJSONObject("storage")?.optString("label"),
                    storageShared = o.optJSONObject("storage")?.optString("shared")?.ifEmpty { null },
                    noticePattern = o.optJSONObject("notice")?.optString("pattern")?.ifEmpty { null }?.let(::Regex),
                    noticeText = o.optJSONObject("notice")?.getString("text"),
                    noticeFields = noticeFields(o.optJSONObject("notice")?.optJSONObject("fields")),
                    images = images,
                    services = o.optJSONArray("services")?.let { a -> (0 until a.length()).map { service(a.getJSONObject(it)) } }.orEmpty(),
                    arches = o.optJSONArray("arches")?.strings().orEmpty(),
                    update = updateSpec(o.optJSONObject("update"), images),
                    openable = o.optBoolean("openable", true),
                    authSetup = authSetupSpec(o.optJSONObject("authSetup")),
                    setupNotice = o.optBoolean("setupNotice", false),
                    after = o.optJSONArray("after")?.strings().orEmpty(),
                    connection = o.optJSONObject("connection")?.let { connection ->
                        ModuleConnection(connection.getString("username"), connection.getString("passwordFile"))
                    },
                    gate = o.optJSONObject("gate")?.let { g ->
                        val internal = g.getInt("internalPort")
                        require(internal in 1024..65535 && internal != o.getInt("port")) { "${o.getString("id")}: gate.internalPort must be another port above 1023" }
                        val open = g.optJSONArray("open")?.strings().orEmpty()
                        require(open.all { it.startsWith("/") && !it.startsWith(GateCore.PREFIX) }) { "${o.getString("id")}: gate.open paths start with /" }
                        val closed = g.optJSONArray("closed")?.strings().orEmpty()
                        require(closed.all { it.startsWith("/") }) { "${o.getString("id")}: gate.closed paths start with /" }
                        GateSpec(internal, open, g.optBoolean("appAuth", false), closed,
                            g.optJSONArray("credentials")?.strings().orEmpty().map { it.lowercase() }, g.optBoolean("rewriteHost", false))
                    },
                )
            }
        }

        private fun noticeFields(o: JSONObject?): List<NoticeField> {
            if (o == null) return emptyList()
            return o.keys().asSequence().sorted().map { name ->
                val f = o.getJSONObject(name)
                NoticeField(name, f.getString("file"), f.optString("pattern").ifEmpty { null }?.let { Regex(it, RegexOption.MULTILINE) })
            }.toList()
        }

        private fun authSetupSpec(o: JSONObject?): AuthSetupSpec? {
            if (o == null) return null
            val kind = o.optString("kind").trim()
            if (kind.isEmpty()) return null
            return AuthSetupSpec(
                kind = kind,
                dataDir = o.optString("dataDir").trim().trim('/'),
            )
        }

        private fun updateSpec(o: JSONObject?, images: Map<String, String>): UpdateSpec {
            if (o == null) return UpdateSpec(if (images.isNotEmpty()) "oci" else "manual")
            return UpdateSpec(
                kind = o.optString("kind").ifEmpty { if (images.isNotEmpty()) "oci" else "manual" },
                packages = o.optJSONArray("packages")?.strings().orEmpty(),
                file = o.optString("file").ifEmpty { null },
                target = o.optString("target").ifEmpty { null },
                source = o.optString("source").ifEmpty { null },
                packageName = o.optString("package").ifEmpty { null },
                venv = o.optString("venv").ifEmpty { null },
            )
        }

        private fun service(o: JSONObject) = ServiceDef(
            name = o.getString("name"),
            image = o.optString("image").ifEmpty { null },
            run = o.optJSONArray("run")?.strings(),
            args = o.optJSONArray("args")?.strings().orEmpty(),
            env = o.optJSONObject("env")?.toMap().orEmpty(),
            binds = o.optJSONArray("binds")?.let { a ->
                (0 until a.length()).map { a.getJSONArray(it).let { b -> b.getString(0) to b.getString(1) } }
            }.orEmpty(),
            sysvipc = o.optBoolean("sysvipc"),
        )

        private fun JSONArray.strings() = (0 until length()).map(::getString)

        private fun JSONObject.toMap(): Map<String, String> = keys().asSequence().associateWith(::getString)
    }
}
