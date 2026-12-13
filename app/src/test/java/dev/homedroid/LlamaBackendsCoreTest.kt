package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaBackendsCoreTest {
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
}
