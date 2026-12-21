package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class GitDeployPollTest {
    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val other = "fedcba9876543210fedcba9876543210fedcba98"

    @Test fun cleanOutput() {
        assertEquals(sha, GitDeploy.parseRemoteHead(listOf("$sha\trefs/heads/main"), "main"))
        assertEquals(sha, GitDeploy.parseRemoteHead(listOf(sha), "main"))
    }

    @Test fun warningLinesAreIgnored() {
        val lines = listOf("warning: redirecting to https://x/", "$sha\trefs/heads/main", "proot warning: can't sanitize binding")
        assertEquals(sha, GitDeploy.parseRemoteHead(lines, "main"))
        assertEquals(GitDeploy.Poll.UpToDate, GitDeploy.poll(0, lines, "main", sha))
    }

    @Test fun trailingNewlineInStoredCommit() {
        assertEquals(GitDeploy.Poll.UpToDate, GitDeploy.poll(0, listOf(sha), "main", "$sha\n"))
        assertEquals(GitDeploy.Poll.Redeploy, GitDeploy.poll(0, listOf(sha), "main", other))
        assertEquals(GitDeploy.Poll.Redeploy, GitDeploy.poll(0, listOf(sha), "main", null))
    }

    @Test fun emptyOutputFails() {
        assertNull(GitDeploy.parseRemoteHead(emptyList(), "main"))
        assertTrue(GitDeploy.poll(0, emptyList(), "main", sha) is GitDeploy.Poll.Failed)
    }

    @Test fun multipleRefsPreferExact() {
        val lines = listOf("$other\trefs/heads/x/refs/heads/main", "$sha\trefs/heads/main")
        assertEquals(sha, GitDeploy.parseRemoteHead(lines, "main"))
    }

    @Test fun ambiguousRefsAreNotGuessed() {
        val lines = listOf("$sha\trefs/heads/a/main", "$other\trefs/heads/b/main")
        assertNull(GitDeploy.parseRemoteHead(lines, "main"))
    }

    @Test fun nonZeroExitReportsLastLine() {
        val r = GitDeploy.poll(128, listOf("fatal: unable to access", "Could not resolve host: github.com"), "main", sha)
        assertTrue(r is GitDeploy.Poll.Failed)
        assertTrue((r as GitDeploy.Poll.Failed).reason.contains("Could not resolve host"))
    }
}
