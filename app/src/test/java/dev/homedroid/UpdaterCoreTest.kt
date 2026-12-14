package dev.homedroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class UpdaterCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    // sha256("hello")
    private val hello = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"

    @Test fun parsesSha256sumOutput() {
        val sums = UpdaterCore.parseSums("$hello  homedroid-1.3.0-arm64-v8a.apk\n${hello.uppercase()} *homedroid-1.3.0-universal.apk\nnot a line\n\n")
        assertEquals(hello, sums["homedroid-1.3.0-arm64-v8a.apk"])
        assertEquals(hello, sums["homedroid-1.3.0-universal.apk"])
        assertEquals(2, sums.size)
        // A name with a path is never trusted as a plain file name.
        assertTrue(UpdaterCore.parseSums("$hello  ../evil.apk").isEmpty())
    }

    @Test fun verifiesTheDownloadAgainstTheListedHash() {
        val apk = tmp.newFile("update.apk").apply { writeText("hello") }
        UpdaterCore.verify(apk, "a.apk", mapOf("a.apk" to hello))
        UpdaterCore.verify(apk, "a.apk", null) // release without SHA256SUMS: the signer check alone applies
        assertThrows(IOException::class.java) { UpdaterCore.verify(apk, "a.apk", mapOf("a.apk" to "0".repeat(64))) }
        assertThrows(IOException::class.java) { UpdaterCore.verify(apk, "a.apk", mapOf("b.apk" to hello)) }
    }

    @Test fun refusesDownloadsOverTheCap() {
        UpdaterCore.checkSize(-1, 0)
        UpdaterCore.checkSize(UpdaterCore.MAX_APK_BYTES, UpdaterCore.MAX_APK_BYTES)
        assertThrows(IOException::class.java) { UpdaterCore.checkSize(UpdaterCore.MAX_APK_BYTES + 1, 0) }
        assertThrows(IOException::class.java) { UpdaterCore.checkSize(-1, UpdaterCore.MAX_APK_BYTES + 1) }
    }
}
