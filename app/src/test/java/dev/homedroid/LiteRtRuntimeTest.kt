package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LiteRtRuntimeTest {
    @Test fun modelsNeedABundleAndAndroid10() {
        assertEquals(LiteRtRuntime.UNSUPPORTED_CPU, LiteRtRuntime.unsupportedReason(hasBundle = false, sdk = 35))
        assertEquals(LiteRtRuntime.UNSUPPORTED_CPU, LiteRtRuntime.unsupportedReason(hasBundle = false, sdk = 26))
        assertEquals(LiteRtRuntime.UNSUPPORTED_ANDROID, LiteRtRuntime.unsupportedReason(hasBundle = true, sdk = 26))
        assertEquals(LiteRtRuntime.UNSUPPORTED_ANDROID, LiteRtRuntime.unsupportedReason(hasBundle = true, sdk = 28))
        assertEquals(null, LiteRtRuntime.unsupportedReason(hasBundle = true, sdk = 29))
        assertEquals(null, LiteRtRuntime.unsupportedReason(hasBundle = true, sdk = 36))
    }

    @Test fun libraryPathIncludesRuntimeAndDispatchBeforeTheLinker() {
        val dir = File("/data/user/0/dev.homedroid/files/ai/runtime")
        assertEquals(
            listOf(
                "/system/bin/env",
                "LD_LIBRARY_PATH=/data/user/0/dev.homedroid/files/ai/runtime:/data/user/0/dev.homedroid/files/ai/runtime/dispatch:/vendor/lib64:/system/lib64",
                "/system/bin/linker64",
                "/data/user/0/dev.homedroid/files/ai/runtime/litertlm-server",
                "--port", "8091",
            ),
            LiteRtRuntime.argv("arm64-v8a", dir, "litertlm-server", listOf("--port", "8091")),
        )
        assertEquals("/system/bin/linker64", LiteRtRuntime.argv("x86_64", dir, "litertlm-server", emptyList())[2])
        assertEquals("/system/bin/linker", LiteRtRuntime.argv("armeabi-v7a", dir, "litertlm-server", emptyList())[2])
    }
}
