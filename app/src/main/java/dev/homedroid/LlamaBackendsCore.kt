package dev.homedroid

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
}
