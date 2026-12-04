package dev.homedroid

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleConnectionCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun catalogConnectionReadsOnlyTheInstalledDefaultPassword() {
        val parsed = Apps.parse(java.io.File("src/main/assets/apps.json").readText()).single { it.id == "mosquitto" }
        val connection = checkNotNull(parsed.connection)
        val root = tmp.newFolder("alpine")
        val password = root.resolve("var/lib/homedroid-mosquitto/default-password")
        assertEquals("homedroid", connection.username)
        assertNull(connection.password(root))
        password.parentFile.mkdirs()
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
