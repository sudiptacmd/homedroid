package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LlamaRuntimeTest {
    @Test fun devicesAreReadFromListDevicesOutput() {
        val out = """
            load_backend: loaded Vulkan backend from /data/user/0/dev.homedroid/files/ai/runtime/libggml-vulkan.so
            load_backend: loaded CPU backend from /data/user/0/dev.homedroid/files/ai/runtime/libggml-cpu-android_armv8.6_1.so
            Available devices:
              Vulkan0: Samsung Xclipse 940 (11010 MiB, 9000 MiB free)
              GPUOpenCL: QUALCOMM Adreno(TM) 750 (7365 MiB, 7365 MiB free)
        """.trimIndent()
        assertEquals(listOf("Vulkan0" to "Samsung Xclipse 940", "GPUOpenCL" to "QUALCOMM Adreno(TM) 750"), LlamaRuntime.parseDevices(out))
        assertEquals(emptyList<Pair<String, String>>(), LlamaRuntime.parseDevices("Available devices:\n"))
    }

    @Test fun modelsNeedABundleAndAndroid10() {
        assertEquals(LlamaRuntime.UNSUPPORTED_CPU, LlamaRuntime.unsupportedReason(hasBundle = false, sdk = 35))
        assertEquals(LlamaRuntime.UNSUPPORTED_CPU, LlamaRuntime.unsupportedReason(hasBundle = false, sdk = 26))
        assertEquals(LlamaRuntime.UNSUPPORTED_ANDROID, LlamaRuntime.unsupportedReason(hasBundle = true, sdk = 26))
        assertEquals(LlamaRuntime.UNSUPPORTED_ANDROID, LlamaRuntime.unsupportedReason(hasBundle = true, sdk = 28))
        assertEquals(null, LlamaRuntime.unsupportedReason(hasBundle = true, sdk = 29))
        assertEquals(null, LlamaRuntime.unsupportedReason(hasBundle = true, sdk = 36))
    }

    @Test fun libraryPathIsSetByEnvRightBeforeTheLinker() {
        val dir = File("/data/user/0/dev.homedroid/files/ai/runtime")
        assertEquals(
            listOf(
                "/system/bin/env",
                "LD_LIBRARY_PATH=/data/user/0/dev.homedroid/files/ai/runtime:/vendor/lib64:/system/lib64",
                "/system/bin/linker64",
                "/data/user/0/dev.homedroid/files/ai/runtime/llama-server",
                "--port", "8091",
            ),
            LlamaRuntime.argv("arm64-v8a", dir, "llama-server", listOf("--port", "8091")),
        )
        assertEquals("/system/bin/linker64", LlamaRuntime.argv("x86_64", dir, "llama-server", emptyList())[2])
        assertEquals("/system/bin/linker", LlamaRuntime.argv("armeabi-v7a", dir, "llama-server", emptyList())[2])
    }
}
