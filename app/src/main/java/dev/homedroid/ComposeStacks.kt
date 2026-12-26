package dev.homedroid

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * Persistence and Supervisor spec builder for user-defined OCI Compose stacks.
 * Stacks live in `<paths.root>/compose-stacks.json`; pulled OCI rootfs layers live in
 * `<paths.root>/images/stack-<id>-<service>` and volumes in `<paths.root>/stacks/<id>/volumes/`.
 */
class ComposeStacks(private val ctx: Context, private val paths: Paths) {
    private val store = File(paths.root, "compose-stacks.json")

    fun all(): List<ComposeCore.StackDef> = synchronized(LOCK) {
        stacksCache.get(store) { file ->
            try {
                val arr = JSONArray(file.readText())
                (0 until arr.length()).map { ComposeCore.fromJson(arr.getJSONObject(it)) }
            } catch (_: Exception) {
                emptyList()
            }
        } ?: emptyList()
    }

    fun get(id: String): ComposeCore.StackDef? = all().firstOrNull { it.id == id }

    fun stackDir(id: String): File = File(paths.root, "stacks/$id")

    fun imageDir(stackId: String, serviceName: String): File =
        File(paths.root, "images/${ComposeCore.imageKey(stackId, serviceName)}")

    fun create(name: String, yaml: String): ComposeCore.StackDef = synchronized(LOCK) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Stack name is required" }
        val services = ComposeCore.parseCompose(yaml)
        val existing = all()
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
        val existing = all()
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
        val existing = all()
        val cur = existing.firstOrNull { it.id == id } ?: throw NoSuchElementException("Unknown stack '$id'")
        val updated = cur.copy(enabled = enabled)
        save(existing.map { if (it.id == id) updated else it })
        updated
    }

    fun remove(id: String): ComposeCore.StackDef? = synchronized(LOCK) {
        val existing = all()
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
        store.parentFile?.mkdirs()
        val arr = JSONArray()
        stacks.forEach { arr.put(ComposeCore.toJson(it)) }
        val tmp = File(store.parentFile, "${store.name}.tmp")
        tmp.writeText(arr.toString(2))
        if (!tmp.renameTo(store)) {
            store.writeText(arr.toString(2))
            tmp.delete()
        }
        stacksCache.invalidate(store)
    }

    companion object {
        private val LOCK = Any()
        private val stacksCache = StatFileCache<List<ComposeCore.StackDef>>(maxEntries = 4)
    }
}
