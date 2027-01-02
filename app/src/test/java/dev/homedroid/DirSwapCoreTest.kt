package dev.homedroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DirSwapCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val delete: (File) -> Unit = { it.deleteRecursively() }
    private val keep = listOf("node_modules")

    private fun dir(name: String, vararg files: String) = File(tmp.root, name).apply {
        for (f in files) File(this, f).apply { parentFile!!.mkdirs(); writeText(name) }
    }

    @Test fun replaceSwapsInTheNewFolderAndCarriesDependencies() {
        val dest = dir("app", "old.txt", "node_modules/dep")
        val fresh = dir("fresh", "new.txt")
        val old = File(tmp.root, "app.old")
        DirSwapCore.replace(fresh, dest, old, keep, delete)
        assertTrue(File(dest, "new.txt").isFile)
        assertTrue(File(dest, "node_modules/dep").isFile)
        assertFalse(File(dest, "old.txt").exists())
        assertFalse(old.exists())
        assertFalse(fresh.exists())
    }

    @Test fun aFailedSwapKeepsTheOldFolder() {
        val dest = dir("app", "old.txt")
        val missing = File(tmp.root, "never-built")
        assertThrows(IOException::class.java) { DirSwapCore.swap(missing, dest, File(tmp.root, "app.old"), delete) }
        assertTrue(File(dest, "old.txt").isFile)
    }

    @Test fun recoverRestoresTheOldFolderAfterDyingBetweenTheRenames() {
        val old = dir("app.old", "old.txt")
        val dest = File(tmp.root, "app")
        DirSwapCore.recover(dest, old, keep, delete)
        assertTrue(File(dest, "old.txt").isFile)
        assertFalse(old.exists())
    }

    @Test fun recoverFinishesASwapThatDiedBeforeCleaningUp() {
        val old = dir("app.old", "old.txt", "node_modules/dep")
        val dest = dir("app", "new.txt")
        DirSwapCore.recover(dest, old, keep, delete)
        assertTrue(File(dest, "new.txt").isFile)
        assertTrue(File(dest, "node_modules/dep").isFile)
        assertFalse(old.exists())
    }

    @Test fun failedCarryInReplaceLeavesOldDependenciesForRecover() {
        val dest = dir("app", "old.txt", "node_modules/dep")
        val fresh = dir("fresh", "new.txt")
        val old = File(tmp.root, "app.old")
        assertThrows(IOException::class.java) {
            DirSwapCore.replace(fresh, dest, old, keep, delete) { _, _ -> false }
        }
        assertTrue(File(dest, "new.txt").isFile)
        assertFalse(File(dest, "node_modules").exists())
        assertTrue(File(old, "node_modules/dep").isFile)

        DirSwapCore.recover(dest, old, keep, delete)
        assertTrue(File(dest, "new.txt").isFile)
        assertTrue(File(dest, "node_modules/dep").isFile)
        assertFalse(old.exists())
    }

    @Test fun failedCarryInRecoverLeavesOldTreeUntilRetrySucceeds() {
        val both = listOf("node_modules", ".venv")
        val old = dir("app.old", "old.txt", "node_modules/dep", ".venv/py")
        val dest = dir("app", "new.txt")
        assertThrows(IOException::class.java) {
            DirSwapCore.recover(dest, old, both, delete) { src, dst ->
                if (src.name == ".venv") false else src.renameTo(dst)
            }
        }
        assertTrue(File(dest, "node_modules/dep").isFile)
        assertFalse(File(dest, ".venv").exists())
        assertTrue(File(old, ".venv/py").isFile)

        DirSwapCore.recover(dest, old, both, delete)
        assertTrue(File(dest, "node_modules/dep").isFile)
        assertTrue(File(dest, ".venv/py").isFile)
        assertFalse(old.exists())
    }
}
