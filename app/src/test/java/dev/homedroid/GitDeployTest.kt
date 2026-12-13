package dev.homedroid

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Runs the real build script against local repositories (skipped when the host has no git). */
class GitDeployTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sh(dir: File?, env: Map<String, String>, script: String): Pair<Int, String> {
        val pb = ProcessBuilder("sh", "-euc", script).redirectErrorStream(true)
        dir?.let { pb.directory(it) }
        pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    private fun gitAvailable() = runCatching { sh(null, emptyMap(), "git --version").first == 0 }.getOrDefault(false)

    private fun upstream(): File {
        val src = tmp.newFolder("upstream")
        val env = mapOf("HOME" to tmp.newFolder("h0").path, "GIT_AUTHOR_NAME" to "t", "GIT_AUTHOR_EMAIL" to "t@t",
            "GIT_COMMITTER_NAME" to "t", "GIT_COMMITTER_EMAIL" to "t@t")
        File(src, "index.html").writeText("hi")
        val (rc, out) = sh(src, env, "git init -q -b main && git add . && git commit -q -m first")
        assertEquals(out, 0, rc)
        return src
    }

    private fun build(upstream: File, base: File, home: File): Pair<Int, String> {
        val meta = File(base, "meta").apply { mkdirs() }
        val script = "dir=${base.path}/app\nmeta=${meta.path}\n" + GitDeploy.fetchScript("app", meta.path)
        return sh(base, mapOf("HOME" to home.path, "REPO" to upstream.path, "BRANCH" to "main"), script)
    }

    @Test fun cloneKeepsTheRepositoryOutsideTheServedTree() {
        assumeTrue(gitAvailable())
        val up = upstream()
        val base = tmp.newFolder("b1")
        val (rc, out) = build(up, base, tmp.newFolder("h1"))
        assertEquals(out, 0, rc)
        val app = File(base, "app")
        assertTrue("project holds only a gitdir pointer", File(app, ".git").isFile)
        assertTrue(File(app, ".git").readText().contains("meta/app.git"))
        assertTrue(File(base, "meta/app.git/config").isFile)
        assertTrue(File(app, "index.html").isFile)
        // Rebuilding reuses the separate repository.
        val (rc2, out2) = build(up, base, tmp.newFolder("h1b"))
        assertEquals(out2, 0, rc2)
        assertTrue(File(app, ".git").isFile)
    }

    @Test fun credentialsAreNeverStoredInTheRemoteUrl() {
        assumeTrue(gitAvailable())
        val script = GitDeploy.fetchScript("app")
        val clean = script.lines().first { it.startsWith("clean=") }
        fun cleaned(repo: String) = sh(null, mapOf("REPO" to repo), "$clean; printf '%s' \"\$clean\"").second
        assertEquals("https://github.com/o/r.git", cleaned("https://user:tok@github.com/o/r.git"))
        assertEquals("https://github.com/o/r.git", cleaned("https://tok@github.com/o/r.git"))
        assertEquals("http://h:8080/o/r.git", cleaned("http://u:p@w@h:8080/o/r.git"))
        assertEquals("git@github.com:o/r.git", cleaned("git@github.com:o/r.git"))
        assertEquals("https://github.com/o/r.git", cleaned("https://github.com/o/r.git"))
        assertTrue(script.contains("--separate-git-dir"))
        assertFalse(script.contains("set-url origin \"\$REPO\""))
    }

    @Test fun legacyInTreeCheckoutIsMigratedAndScrubbed() {
        assumeTrue(gitAvailable())
        val up = upstream()
        val base = tmp.newFolder("b2")
        val app = File(base, "app")
        val home = tmp.newFolder("h2")
        val (rc0, out0) = sh(base, mapOf("HOME" to home.path),
            "git clone -q --depth 1 file://${up.path} app && cd app && git remote set-url origin https://user:s3cr3t-token@example.invalid/o/r.git")
        assertEquals(out0, 0, rc0)
        assertTrue(File(app, ".git/config").readText().contains("s3cr3t-token"))
        val (rc, out) = build(up, base, home)
        assertEquals(out, 0, rc)
        assertTrue("pointer file, not a directory", File(app, ".git").isFile)
        assertFalse(File(app, ".git").readText().contains("s3cr3t-token"))
        val moved = File(base, "meta/app.git")
        assertTrue(moved.isDirectory)
        assertFalse("token scrubbed from the moved config", File(moved, "config").readText().contains("s3cr3t-token"))
        assertTrue(File(app, "index.html").isFile)
    }
}
