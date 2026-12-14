package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NoticeCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun readsAdGuardPasswordFromItsFileInsideTheRootfs() {
        val root = tmp.newFolder("alpine")
        val dir = root.resolve("var/lib/adguardhome").apply { mkdirs() }
        val path = "/var/lib/adguardhome/.initial-password"
        assertNull(SecretFileCore.read(root, null, path, null))
        dir.resolve(".initial-password").writeText("Abc123XYZ789qrst")
        assertEquals("Abc123XYZ789qrst", SecretFileCore.read(root, null, path, null))
    }

    @Test fun patternPicksTheSecretLineOutOfAConfigFile() {
        val root = tmp.newFolder("alpine")
        root.resolve("var/lib/aria2").mkdirs()
        root.resolve("var/lib/aria2/aria2.conf").writeText("dir=/media\nrpc-secret=0123abcd\nrpc-listen-port=6800\n")
        val re = Regex("^rpc-secret=(\\S+)$", RegexOption.MULTILINE)
        assertEquals("0123abcd", SecretFileCore.read(root, null, "/var/lib/aria2/aria2.conf", re))
        assertNull(SecretFileCore.extract("dir=/media\n", re))
        assertNull(SecretFileCore.extract("rpc-secret=" + "x".repeat(200), re))
    }

    @Test fun rejectsEscapesMalformedAndOversizedContent() {
        val root = tmp.newFolder("alpine")
        tmp.newFile("outside").writeText("secret")
        assertNull(SecretFileCore.read(root, null, "/../outside", null))
        root.resolve("p").writeText("two\nlines")
        assertNull(SecretFileCore.read(root, null, "/p", null))
        root.resolve("p").writeText("x".repeat(70000))
        assertNull(SecretFileCore.read(root, null, "/p", Regex("(x+)")))
    }

    @Test fun readsDataDirPaths() {
        val data = tmp.newFolder("data")
        data.resolve("pw").writeText("secret1\n")
        assertEquals("secret1", SecretFileCore.read(tmp.newFolder("alpine"), data, "@data/pw", null))
        assertNull(SecretFileCore.read(tmp.newFolder("alpine2"), null, "@data/pw", null))
    }

    @Test fun rendersAllFieldsOrNothing() {
        val fields = listOf(NoticeField("user", "/u", null), NoticeField("password", "/p", null))
        val values = mapOf("/u" to "admin", "/p" to "pw1")
        assertEquals("Login: admin / pw1", NoticeCore.render("Login: {user} / {password}", fields) { values[it.path] })
        assertNull(NoticeCore.render("Login: {user} / {password}", fields) { if (it.path == "/p") null else values[it.path] })
        assertEquals("static", NoticeCore.render("static", emptyList()) { null })
    }

    @Test fun maskedRenderNeverCarriesTheSecret() {
        val fields = listOf(NoticeField("user", "/u", null), NoticeField("password", "/p", null))
        val values = mapOf("/u" to "admin", "/p" to "pw1")
        val masked = NoticeCore.render("Login: {user} / {password}", fields, mask = true) { values[it.path] }
        assertEquals("Login: ${NoticeCore.MASK} / ${NoticeCore.MASK}", masked)
        assertFalse(masked!!.contains("pw1") || masked.contains("admin"))
        // Not generated yet: still no notice at all, masked or not.
        assertNull(NoticeCore.render("Login: {user} / {password}", fields, mask = true) { if (it.path == "/p") null else values[it.path] })
    }

    @Test fun parsesFileBackedNoticesFromTheCatalog() {
        val json = """[{"id":"x","name":"X","description":"d","port":1,"install":"true","run":["true"],
            "notice":{"fields":{"b":{"file":"/b"},"a":{"file":"/a","pattern":"k=(.+)"}},"text":"{a} {b}"}}]"""
        val app = Apps.parse(json).single()
        assertNull(app.noticePattern)
        assertEquals(listOf("a", "b"), app.noticeFields.map { it.name })
        assertEquals("/a", app.noticeFields[0].path)
        assertEquals("k=(.+)", app.noticeFields[0].pattern?.pattern)
        assertNull(app.noticeFields[1].pattern)
    }
}
