package dev.homedroid

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleConnectionCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun readsOnlyTheInstalledDefaultPassword() {
        val connection = ModuleConnection("homedroid", "/var/lib/module/default-password")
        val root = tmp.newFolder("alpine")
        val dir = root.resolve("var/lib/module").apply { mkdirs() }
        val password = dir.resolve("default-password")
        assertNull(connection.password(root))
        password.writeText("0987654321abcdef\n")
        assertEquals("0987654321abcdef", connection.password(root))
        for (invalid in listOf("", "\n", "two\nlines", "trailing space ", "x".repeat(129))) {
            password.writeText(invalid)
            assertNull(connection.password(root))
        }
    }

    @Test fun pathEscapesAndNonFilesAreRejected() {
        val root = tmp.newFolder("alpine")
        val outside = tmp.newFile("outside").apply { writeText("secret") }
        val path = root.resolve("password")
        assertNull(ModuleConnection("homedroid", "../outside").password(root))
        path.mkdir()
        assertNull(ModuleConnection("homedroid", "/password").password(root))
        path.delete()
        Files.createSymbolicLink(path.toPath(), outside.toPath())
        assertNull(ModuleConnection("homedroid", "/password").password(root))
    }
}
