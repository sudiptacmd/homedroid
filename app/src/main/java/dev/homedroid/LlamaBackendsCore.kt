package dev.homedroid

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Which of the runtime's ggml backend libraries llama.cpp may find (#213).
 *
 * The runtime is built with GGML_BACKEND_DL: at startup every llama.cpp program calls
 * ggml_backend_load_all(), which loads each libggml-<name>*.so it finds in the executable's
 * folder and the working directory, before any `--device`/`-ngl` flag is looked at. The Vulkan
 * backend aborts (exit 134, "Vulkan 1.2 required") when it registers on a phone whose driver
 * is older, so CPU runs must not be able to find it at all.
 */
object LlamaBackendsCore {
    /** Folder inside the runtime that holds links to the CPU backends only; the working directory of CPU runs. */
    const val CPU_DIR = ".cpu-backends"

    private val CPU_BACKEND = Regex("^libggml-cpu.*\\.so$")

    /** The runtime files to link into [CPU_DIR]: the CPU backend variants, never a GPU backend. */
    fun cpuBackendFiles(names: List<String>): List<String> = names.filter { CPU_BACKEND.matches(it) }.sorted()

    /** Whether a run that ended with [exitCode] and [output] died because the GPU driver is too old for llama.cpp. */
    fun gpuUnsupported(exitCode: Int, output: String): Boolean =
        exitCode == 134 || output.contains("Vulkan 1.2 required", ignoreCase = true)

    /**
     * Makes [cpuDir] hold exactly the CPU backends of [runtimeDir]: a symlink to each, or, where
     * the filesystem refuses symlinks, a copy. Cheap enough to run on every reconcile: it only
     * touches what is wrong. A link that points anywhere but the current file, and a copy whose
     * size or modification time differs from it (the runtime was replaced), are rebuilt.
     */
    fun syncCpuDir(runtimeDir: File, cpuDir: File) {
        cpuDir.mkdirs()
        val want = cpuBackendFiles(runtimeDir.list().orEmpty().toList())
        cpuDir.listFiles()?.filter { it.name !in want }?.forEach { it.deleteRecursively() }
        for (name in want) {
            val src = File(runtimeDir, name)
            val link = File(cpuDir, name)
            if (isCurrent(src, link)) continue
            Files.deleteIfExists(link.toPath())
            try { Files.createSymbolicLink(link.toPath(), src.absoluteFile.toPath()) }
            catch (_: Exception) { Files.copy(src.toPath(), link.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES) }
        }
    }

    private fun isCurrent(src: File, link: File): Boolean {
        val p = link.toPath()
        if (Files.isSymbolicLink(p)) return try { Files.readSymbolicLink(p) == src.absoluteFile.toPath() && src.exists() } catch (_: Exception) { false }
        return link.isFile && link.length() == src.length() && link.lastModified() == src.lastModified()
    }

    /**
     * Arguments for `llama-bench`, adding `-t <threads>` when [threads] > 0 so benchmarks match
     * `llama-server`'s thread count instead of defaulting to all cores on big.LITTLE SoCs (#277).
     */
    fun benchArgs(modelPath: String, threads: Int = 0, extraArgs: List<String> = emptyList()): List<String> = buildList {
        addAll(listOf("-m", modelPath, "-p", "128", "-n", "48", "-r", "2", "-o", "json"))
        if (threads > 0) addAll(listOf("-t", threads.toString()))
        addAll(extraArgs)
    }
}
