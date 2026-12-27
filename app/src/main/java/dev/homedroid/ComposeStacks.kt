package dev.homedroid

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.IOException

/**
 * Persistence and Supervisor spec builder for user-defined OCI Compose stacks.
 * Stacks live in `<paths.root>/compose-stacks.json`; pulled OCI rootfs layers live in
 * `<paths.root>/images/stack-<id>-<service>` and volumes in `<paths.root>/stacks/<id>/volumes/`.
 */
class ComposeStacks(private val ctx: Context, private val paths: Paths) {
    private val store = File(paths.root, "compose-stacks.json")

    fun all(): List<ComposeCore.StackDef> = synchronized(LOCK) {
        // For reading only: changes go through readStacks, which refuses a damaged file.
        stacksCache.get(store) { file -> runCatching { readStacks(file) }.getOrDefault(emptyList()) } ?: emptyList()
    }

    fun get(id: String): ComposeCore.StackDef? = all().firstOrNull { it.id == id }

    fun stackDir(id: String): File = File(paths.root, "stacks/$id")

    fun imageDir(stackId: String, serviceName: String): File =
        File(paths.root, "images/${ComposeCore.imageKey(stackId, serviceName)}")

    fun create(name: String, yaml: String): ComposeCore.StackDef = synchronized(LOCK) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Stack name is required" }
        val services = ComposeCore.parseCompose(yaml)
        val existing = readStacks(store)
        val base = ComposeCore.slugify(cleanName)
        var id = base
        var n = 2
        while (existing.any { it.id == id }) {
            id = "${base.take(36)}-$n"
            n++
        }
        val stack = ComposeCore.StackDef(
            id = id,
            name = cleanName,
            yaml = yaml,
            enabled = true,
            services = services,
            createdAt = System.currentTimeMillis() / 1000L,
        )
        save(existing + stack)
        stack
    }

    fun update(id: String, yaml: String, name: String? = null): ComposeCore.StackDef = synchronized(LOCK) {
        val existing = readStacks(store)
        val cur = existing.firstOrNull { it.id == id } ?: throw NoSuchElementException("Unknown stack '$id'")
        val services = ComposeCore.parseCompose(yaml)
        val updated = cur.copy(
            name = name?.trim()?.takeIf { it.isNotEmpty() } ?: cur.name,
            yaml = yaml,
            services = services,
        )
        save(existing.map { if (it.id == id) updated else it })
        updated
    }

    fun setEnabled(id: String, enabled: Boolean): ComposeCore.StackDef = synchronized(LOCK) {
        val existing = readStacks(store)
        val cur = existing.firstOrNull { it.id == id } ?: throw NoSuchElementException("Unknown stack '$id'")
        val updated = cur.copy(enabled = enabled)
        save(existing.map { if (it.id == id) updated else it })
        updated
    }

    fun remove(id: String): ComposeCore.StackDef? = synchronized(LOCK) {
        val existing = readStacks(store)
        val cur = existing.firstOrNull { it.id == id } ?: return null
        save(existing.filterNot { it.id == id })
        cur
    }

    /**
     * Builds deterministic [SupervisorCore.Spec] entries for every pulled service in every
     * enabled stack. Uses `alpine.command(...)` (proot) to match Deployments.
     */
    fun specs(alpine: Alpine): List<Spec> {
        val procEnv = alpine.processEnv()
        val out = mutableListOf<Spec>()
        for (stack in all()) {
            if (!stack.enabled) continue
            val sDir = stackDir(stack.id).also { it.mkdirs() }
            for (svc in stack.services) {
                val imgDir = imageDir(stack.id, svc.name)
                Oci.recover(imgDir)
                if (!File(imgDir, Oci.CONFIG_FILE).isFile) continue
                val image = ImageConfig.read(imgDir) ?: continue
                val argv = ComposeCore.startCommand(svc, image)
                if (argv.isEmpty()) continue
                // One stack saved with a volume that can't be resolved must not keep every other service from starting.
                val hosts = runCatching { svc.volumes.map { ComposeCore.resolveHostVolume(sDir.path, it.source) } }.getOrNull() ?: continue
                val binds = svc.volumes.zip(hosts).map { (v, host) ->
                    File(host).mkdirs()
                    // Images are untrusted: a link inside one must not make us create folders outside it.
                    runCatching { RootfsCore.resolve(imgDir, v.target).mkdirs() }
                    host to v.target
                }
                val command = alpine.command(
                    argv = argv,
                    env = svc.env,
                    binds = binds,
                    rootfs = imgDir,
                    workdir = svc.workingDir ?: image.workdir,
                    baseEnv = image.env,
                )
                // Images without env (scratch, distroless) get their variables through proot's own environment.
                val specEnv = if (RootfsCore.envBinary(imgDir) != null) procEnv
                else RootfsCore.hostSafeEnv(image.env + svc.env) + procEnv
                out += Spec(ComposeCore.daemonName(stack.id, svc.name), command, specEnv)
            }
        }
        return out
    }

    private fun save(stacks: List<ComposeCore.StackDef>) {
        writeStacks(store, stacks)
        stacksCache.invalidate(store)
    }

    companion object {
        private val LOCK = Any()
        private val stacksCache = StatFileCache<List<ComposeCore.StackDef>>(maxEntries = 4)
        private const val DAMAGED = "The saved Compose stacks file is damaged; nothing was changed"

        /** Every stack in [store] (none if it is missing or empty). Throws [IllegalArgumentException] if damaged. */
        internal fun readStacks(store: File): List<ComposeCore.StackDef> {
            if (!store.exists()) return emptyList()
            return try {
                val text = store.readText()
                if (text.isBlank()) return emptyList()
                val arr = JSONArray(text)
                (0 until arr.length()).map { ComposeCore.fromJson(arr.getJSONObject(it)) }
            } catch (e: Exception) {
                throw IllegalArgumentException(DAMAGED, e)
            }
        }

        /** Replaces [store] atomically, never over a damaged one. */
        internal fun writeStacks(store: File, stacks: List<ComposeCore.StackDef>) {
            readStacks(store)
            store.parentFile?.mkdirs()
            val arr = JSONArray()
            stacks.forEach { arr.put(ComposeCore.toJson(it)) }
            if (!writeDurably(store, arr.toString(2).toByteArray())) throw IOException("Could not save ${store.name}")
        }
    }
}
