package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class AlpineTrustCoreTest {
    private fun cert(body: String) = "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"

    @Test fun detectsIssueOutput() {
        val out = "WARNING: fetching https://dl-cdn.alpinelinux.org/alpine/v3.24/main/armv7/APKINDEX.tar.gz: TLS: server certificate not trusted\nERROR: unable to select packages: ca-certificates (no such package)"
        assertTrue(AlpineTrustCore.isTlsTrustError(out))
    }

    @Test fun ignoresUnrelatedFailures() {
        assertFalse(AlpineTrustCore.isTlsTrustError("ERROR: unable to select packages: foo (no such package)"))
        assertFalse(AlpineTrustCore.isTlsTrustError(""))
        assertTrue(AlpineTrustCore.isTlsTrustError("wget: certificate verify failed"))
    }

    @Test fun extractsPemFromAndroidStyleFile() {
        val file = "Certificate:\n  Data: x\n" + cert("QUJD\nREVG") + "\nmore text"
        assertEquals(listOf(cert("QUJDREVG")), AlpineTrustCore.pemBlocks(file))
        assertTrue(AlpineTrustCore.pemBlocks("junk").isEmpty())
    }

    @Test fun mergeAddsOnlyMissingCerts() {
        val a = cert("AAAA")
        val b = cert("BBBB")
        val merged = AlpineTrustCore.mergeBundle(a, listOf(a + "text", b))
        assertEquals(listOf(a, b), AlpineTrustCore.pemBlocks(merged))
        assertEquals(merged, AlpineTrustCore.mergeBundle(merged, listOf(b)))
    }

    @Test fun mergeIntoEmptyBundle() {
        assertEquals(cert("AAAA"), AlpineTrustCore.mergeBundle("", listOf(cert("AAAA"))))
        assertEquals("keep", AlpineTrustCore.mergeBundle("keep", listOf("junk")))
    }

    @Test fun httpRepositoriesKeepsComments() {
        val src = "# https://x\nhttps://dl-cdn.alpinelinux.org/alpine/v3.24/main\nhttp://a/b\n"
        assertEquals("# https://x\nhttp://dl-cdn.alpinelinux.org/alpine/v3.24/main\nhttp://a/b\n", AlpineTrustCore.httpRepositories(src))
        assertTrue(AlpineTrustCore.usesHttps(src))
        assertFalse(AlpineTrustCore.usesHttps(AlpineTrustCore.httpRepositories(src)))
    }

    @Test fun runsApkDetection() {
        assertTrue(AlpineTrustCore.runsApk("apk add --no-cache x"))
        assertTrue(AlpineTrustCore.runsApk("set -e\n  apk update && true"))
        assertTrue(AlpineTrustCore.runsApk("true; apk info"))
        assertFalse(AlpineTrustCore.runsApk("echo hi"))
        assertFalse(AlpineTrustCore.runsApk("npm run capk"))
    }
}
