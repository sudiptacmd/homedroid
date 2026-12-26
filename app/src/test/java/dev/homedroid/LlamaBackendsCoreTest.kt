package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LlamaBackendsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun runtime(): File = tmp.newFolder("runtime").also {
        for (n in listOf("llama-server", "libggml-vulkan.so", "libggml-cpu-a.so", "libggml-cpu-b.so")) File(it, n).writeText(n)
    }

    @Test fun syncLinksOnlyCpuBackendsAndDropsStaleEntries() {
        assumeSymlinks()
        val rt = runtime(); val cpu = File(rt, LlamaBackendsCore.CPU_DIR)
        cpu.mkdirs(); File(cpu, "libggml-vulkan.so").writeText("old"); File(cpu, "libggml-cpu-gone.so").writeText("old")
        LlamaBackendsCore.syncCpuDir(rt, cpu)
        assertEquals(listOf("libggml-cpu-a.so", "libggml-cpu-b.so"), cpu.list()!!.sorted())
        assertEquals("libggml-cpu-a.so", File(cpu, "libggml-cpu-a.so").readText())
        assertTrue(Files.isSymbolicLink(File(cpu, "libggml-cpu-a.so").toPath()))
    }

    @Test fun syncReplacesStaleCopiesAndWrongLinks() {
        assumeSymlinks()
        val rt = runtime(); val cpu = File(rt, LlamaBackendsCore.CPU_DIR)
        cpu.mkdirs()
        File(cpu, "libggml-cpu-a.so").writeText("from an older runtime, longer")      // stale copy
        linkOrSkip(File(cpu, "libggml-cpu-b.so").toPath(), File(tmp.root, "elsewhere").toPath()) // wrong target
        LlamaBackendsCore.syncCpuDir(rt, cpu)
        assertEquals("libggml-cpu-a.so", File(cpu, "libggml-cpu-a.so").readText())
        assertEquals(File(rt, "libggml-cpu-b.so").toPath(), Files.readSymbolicLink(File(cpu, "libggml-cpu-b.so").toPath()))
        LlamaBackendsCore.syncCpuDir(rt, cpu) // idempotent
        assertEquals(2, cpu.list()!!.size)
    }

    @Test fun cpuModeExposesOnlyCpuBackends() {
        val files = listOf(
            "llama-server", "libllama.so", "libggml-base.so", "libggml.so", "libc++_shared.so",
            "libggml-vulkan.so", "libggml-opencl.so",
            "libggml-cpu-android_armv8.6_1.so", "libggml-cpu-android_armv8.0_1.so", ".sha256",
        )
        assertEquals(
            listOf("libggml-cpu-android_armv8.0_1.so", "libggml-cpu-android_armv8.6_1.so"),
            LlamaBackendsCore.cpuBackendFiles(files),
        )
        assertEquals(listOf("libggml-cpu.so"), LlamaBackendsCore.cpuBackendFiles(listOf("libggml-cpu.so", "libggml-vulkan.so")))
        assertEquals(emptyList<String>(), LlamaBackendsCore.cpuBackendFiles(listOf("libggml-vulkan.so", "libggml-opencl.so")))
    }

    @Test fun oldVulkanDriversAreRecognised() {
        assertTrue(LlamaBackendsCore.gpuUnsupported(134, ""))
        assertTrue(LlamaBackendsCore.gpuUnsupported(1, "ggml_vulkan: Error: Vulkan 1.2 required."))
        assertFalse(LlamaBackendsCore.gpuUnsupported(1, "out of memory"))
        assertFalse(LlamaBackendsCore.gpuUnsupported(0, ""))
    }

    @Test fun benchArgsIncludesThreadsOnlyWhenPositive() {
        assertEquals(
            listOf("-m", "/models/qwen.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json", "-t", "4", "-ngl", "0", "-dev", "none"),
            LlamaBackendsCore.benchArgs("/models/qwen.gguf", threads = 4, extraArgs = listOf("-ngl", "0", "-dev", "none")),
        )
        assertEquals(
            listOf("-m", "/models/qwen.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json", "-t", "1", "-ngl", "999", "-dev", "Vulkan0"),
            LlamaBackendsCore.benchArgs("/models/qwen.gguf", threads = 1, extraArgs = listOf("-ngl", "999", "-dev", "Vulkan0")),
        )
        assertEquals(
            listOf("-m", "/models/qwen.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json", "-ngl", "0", "-dev", "none"),
            LlamaBackendsCore.benchArgs("/models/qwen.gguf", threads = 0, extraArgs = listOf("-ngl", "0", "-dev", "none")),
        )
        assertEquals(
            listOf("-m", "/models/qwen.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json", "-ngl", "0", "-dev", "none"),
            LlamaBackendsCore.benchArgs("/models/qwen.gguf", threads = -1, extraArgs = listOf("-ngl", "0", "-dev", "none")),
        )
        assertEquals(
            listOf("-m", "/models/qwen.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json"),
            LlamaBackendsCore.benchArgs("/models/qwen.gguf", threads = Int.MIN_VALUE),
        )
    }

    @Test fun benchArgsDefaultsAndPathsWithSpaces() {
        assertEquals(
            listOf("-m", "/models/My Model.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json"),
            LlamaBackendsCore.benchArgs("/models/My Model.gguf"),
        )
        assertEquals(
            listOf("-m", "/models/My Model.gguf", "-p", "128", "-n", "48", "-r", "2", "-o", "json", "-t", "6", "-ngl", "999", "-dev", "GPUOpenCL"),
            LlamaBackendsCore.benchArgs("/models/My Model.gguf", threads = 6, extraArgs = listOf("-ngl", "999", "-dev", "GPUOpenCL")),
        )
    }
}
