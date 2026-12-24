package dev.homedroid

import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Creates a symbolic link, or returns null where the OS refuses (Windows without admin rights
 * or Developer Mode), so tests can skip just the symlink checks there instead of failing.
 * Anywhere else a failure is a real one and is thrown.
 */
fun symlinkOrNull(link: Path, target: Path): Path? = try {
    Files.createSymbolicLink(link, target)
} catch (e: FileSystemException) {
    if (java.io.File.separatorChar != '\\') throw e
    null
}

/** Creates the link, or skips the calling test where this OS refuses symbolic links. */
fun linkOrSkip(link: Path, target: Path) {
    org.junit.Assume.assumeTrue("this OS doesn't allow the test to create symbolic links", symlinkOrNull(link, target) != null)
}

/** Skips the calling test where this OS refuses symbolic links (the code under test makes them). */
fun assumeSymlinks() {
    val dir = Files.createTempDirectory("links")
    try { linkOrSkip(dir.resolve("probe"), dir) } finally { dir.toFile().deleteRecursively() }
}
