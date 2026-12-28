package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One process of a multi-service app. It runs in the pulled [image] (a key of
 * [AppDef.images]) or, without one, in Alpine. [run] replaces the image's own command;
 * [args] are appended to it. [binds] map "@data/<dir>" (kept in files/appdata/<app>/<dir>),
 * "@storage" (the app's data location), "@image/<dir>" (a folder of the image itself), or "@helpers" (Homedroid helper scripts) onto guest
 * paths. Env values may use {{secret}}, a random per-app password.
 *
 * [linkStore] is an "@data/<dir>" outside [binds]. proot fakes a hard link with symlinks to a
 * hidden file next to the first name, so deleting that folder loses the contents of every other name.
 * With a link store the contents live there instead (see [Apps.linkStore]).
 */
class ServiceDef(
    val name: String,
    val image: String?,
    val run: List<String>?,
    val args: List<String>,
    val env: Map<String, String>,
    val binds: List<Pair<String, String>>,
    val sysvipc: Boolean,
    val workdir: String? = null,
    val replaceCmdWithArgs: Boolean = false,
    val linkStore: String? = null,
)

/** Declarative first-run login protection/setup driver for an app, e.g. "audiobookshelf". */
class AuthSetupSpec(
    val kind: String,
    val dataDir: String = "",
)
/**
 * A login gate in front of the app (see [AppGate]): the app listens on
 * [GateAuthCore.APP_HOST]:[internalPort] and Homedroid on the app's own port. Without a
 * dashboard session only a credential of the kind [auth] (see [GateAuth]) passes, checked
 * against [authFile], the app's configuration inside Alpine. [rewriteHost]: see [AppGate].
 */
class GateSpec(
    val internalPort: Int,
    val auth: String,
    val authFile: String,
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
    /** Further global npm packages the install brings, checked along with [packageName]. */
    val extraPackages: List<String> = emptyList(),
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
    /** Modules automatically installed before this one if missing when installing it. */
    val requires: List<String> = emptyList(),
    /** True for user-defined OCI containers persisted outside assets/apps.json. */
    val custom: Boolean = false,
    /** Homedroid's login in front of the app's web page; null when the app is reached directly. */
    val gate: GateSpec? = null,
) {
    /** Supervisor names of this app's processes (including optional sub-daemons for stop/wipe/restart). */
    val serviceNames get() = when {
        services.isNotEmpty() -> services.map { "$id-${it.name}" }
        id == GentleShellCore.APP_ID -> listOf(GentleShellCore.SSH_DAEMON, GentleShellCore.SERVER_DAEMON)
        id == EngramCloudCore.APP_ID -> EngramCloudCore.ALL_SERVICE_NAMES
        else -> listOf(id)
    }

    /** Currently configured daemon names for UI state aggregation and log listing. */
    fun activeServiceNames(cfg: Config): List<String> = when (id) {
        EngramCloudCore.APP_ID -> EngramCloudCore.activeServiceNames(cfg.engramCloudEnabled)
        else -> serviceNames
    }

    /** Settings key and folder name for this app's data location. */
    val storageKey get() = storageShared ?: id
    /** A custom container's name is free text, so its library folder is named by id instead. */
    val storageFolder get() = storageShared ?: if (custom) id else name
}

/** The app directory: built-in catalog apps plus user-defined custom OCI containers. */
class Apps(ctx: Context, private val paths: Paths) {
    private val appCtx: Context = ctx.applicationContext
    val builtInCatalog: List<AppDef> = loadCatalog(appCtx)
    private val customApps = CustomApps(appCtx)

    /** Built-in catalog merged with current user-defined containers (re-read when custom-apps.json changes). */
    val catalog: List<AppDef>
        get() {
            val custom = customApps.all()
            return if (custom.isEmpty()) builtInCatalog else builtInCatalog + custom.map(CustomAppsCore::toAppDef)
        }

    /** IDs reserved by built-in catalog apps and built-in non-catalog modules. */
    val reservedIds: Set<String> get() = CustomAppsCore.RESERVED_IDS + builtInCatalog.map { it.id }

    private val dir = File(paths.root, "apps").also { it.mkdirs() }

    /** Where [app]'s image [key] is unpacked. */
    fun imageDir(app: AppDef, key: String) = File(paths.root, "images/${app.id}-$key")

    /** Persistent data of [app] that lives outside Alpine and its images. */
    fun dataDir(app: AppDef) = File(paths.root, "appdata/${app.id}")

    /** A random password for [app], created on first use. */
    fun secret(app: AppDef): String = readOrCreateSecret(File(dataDir(app).also { it.mkdirs() }, ".secret"))

    /**
     * Daemon names supervised for [app] right now: an app whose Cloud hosting reuses the shared
     * PostgreSQL has no PostgreSQL daemon of its own, and tracking a daemon that never starts would
     * leave its card showing "stopping" forever. The Cloud daemon is likewise only supervised while
     * that module is installed and on: pausing it keeps local `engram serve` (:7437) running, so the
     * card must not wait for a Cloud daemon that `Services.enabled` leaves out.
     */
    fun activeServiceNames(app: AppDef, cfg: Config, alpine: Alpine): List<String> =
        if (app.id != EngramCloudCore.APP_ID) {
            app.activeServiceNames(cfg)
        } else {
            val pgApp = catalog.firstOrNull { it.id == EngramCloudCore.SHARED_POSTGRES_APP_ID }
            EngramCloudCore.activeServiceNames(
                cfg.engramCloudEnabled,
                sharedPostgres = EngramCloud.postgresMode(this, cfg, alpine, app) == EngramCloudCore.PostgresMode.SHARED,
                sharedPostgresReady = pgApp != null && isInstalled(pgApp) && !cfg.isDisabled(pgApp.id),
            )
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
        return NoticeCore.render(text, app.noticeFields, mask) {
            if (mask) {
                if (SecretFileCore.hasValid(alpineRoot, dataDir(app), it.path, it.pattern)) NoticeCore.MASK else null
            } else {
                SecretFileCore.read(alpineRoot, dataDir(app), it.path, it.pattern)
            }
        }
    }

    fun markInstalled(app: AppDef, on: Boolean) {
        val marker = File(dir, app.id)
        if (on) marker.writeText("") else marker.delete()
    }

    companion object {
        private val SECRET_LOCK = Any()

        /** The password in [f]. An empty file is what an interrupted write left, so it is made again. */
        internal fun readOrCreateSecret(f: File): String = synchronized(SECRET_LOCK) {
            if (!f.exists() || f.length() == 0L) {
                val rnd = java.security.SecureRandom()
                val alphabet = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
                val secret = (1..24).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
                if (!writeDurably(f, secret.toByteArray())) throw java.io.IOException("Could not save ${f.path}")
            }
            f.readText().trim()
        }

        @Volatile private var cachedCatalog: List<AppDef>? = null

        private fun loadCatalog(ctx: Context): List<AppDef> {
            cachedCatalog?.let { return it }
            return synchronized(this) {
                cachedCatalog?.let { return@synchronized it }
                ctx.assets.open("apps.json").bufferedReader().use { parse(it.readText()) }
                    .also { cachedCatalog = it }
            }
        }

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
                    requires = o.optJSONArray("requires")?.strings().orEmpty(),
                    connection = o.optJSONObject("connection")?.let { connection ->
                        ModuleConnection(connection.getString("username"), connection.getString("passwordFile"))
                    },
                    gate = o.optJSONObject("gate")?.let { g ->
                        val internal = g.getInt("internalPort")
                        require(internal in 1024..65535 && internal != o.getInt("port")) { "${o.getString("id")}: gate.internalPort must be another port above 1023" }
                        val auth = g.getString("auth")
                        val file = g.getString("authFile")
                        require(auth in GateAuthCore.KINDS && file.startsWith("/") && ".." !in file.split('/')) { "${o.getString("id")}: unknown gate.auth or gate.authFile" }
                        GateSpec(internal, auth, file, g.optBoolean("rewriteHost", false))
                    },
                )
            }
        }

        /**
         * Returns the ordered list of apps to install when installing [target]: any uninstalled
         * [AppDef.requires] dependencies first (depth-first post-order), followed by [target] itself.
         * Already-installed dependencies, unknown ids, and cycles are skipped safely.
         */
        fun resolveInstallOrder(
            target: AppDef,
            catalogById: Map<String, AppDef>,
            isInstalled: (String) -> Boolean,
        ): List<AppDef> {
            val out = ArrayList<AppDef>()
            val visiting = HashSet<String>()
            val added = HashSet<String>()
            fun visit(app: AppDef, isTarget: Boolean) {
                if (!visiting.add(app.id)) return
                for (depId in app.requires) {
                    if (isInstalled(depId)) continue
                    val dep = catalogById[depId] ?: continue
                    visit(dep, isTarget = false)
                }
                visiting.remove(app.id)
                if ((isTarget || !isInstalled(app.id)) && added.add(app.id)) {
                    out += app
                }
            }
            visit(target, isTarget = true)
            return out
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
                extraPackages = o.optJSONArray("extraPackages")?.strings().orEmpty(),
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
            linkStore = o.optString("linkStore").ifEmpty { null },
        )

        /**
         * [svc]'s link store in [dataDir], created if needed, by its real path (Android's /data/user/0 is a
         * symlink). It must be bound at that same path: proot only follows its links from other binds then.
         */
        fun linkStore(dataDir: File, svc: ServiceDef): File? {
            val name = svc.linkStore?.takeIf { it.startsWith("@data/") } ?: return null
            return File(dataDir, name.removePrefix("@data/")).also { it.mkdirs() }.canonicalFile
        }

        /** What proot's own environment needs to use [store]. */
        fun linkStoreEnv(store: File?): Map<String, String> = store?.let { mapOf("PROOT_L2S_DIR" to it.path) }.orEmpty()

        private fun JSONArray.strings() = (0 until length()).map(::getString)

        private fun JSONObject.toMap(): Map<String, String> = keys().asSequence().associateWith(::getString)
    }
}
