package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootCoreTest {
    @Test fun stateFollowsSwitchAndGrant() {
        assertEquals(RootCore.State.UNAVAILABLE, RootCore.state(suFound = false, enabled = false, granted = null))
        assertEquals(RootCore.State.OFF, RootCore.state(suFound = true, enabled = false, granted = true))
        assertEquals(RootCore.State.PENDING, RootCore.state(suFound = false, enabled = true, granted = null))
        assertEquals(RootCore.State.GRANTED, RootCore.state(suFound = true, enabled = true, granted = true))
        assertEquals(RootCore.State.DENIED, RootCore.state(suFound = true, enabled = true, granted = false))
    }

    @Test fun recognisesRootId() {
        assertTrue(RootCore.isRootId("uid=0(root) gid=0(root) groups=0(root) context=u:r:magisk:s0"))
        assertTrue(RootCore.isRootId("uid=0 gid=0"))
        assertFalse(RootCore.isRootId("uid=10234(u0_a234) gid=10234(u0_a234)"))
        assertFalse(RootCore.isRootId("uid=00"))
        assertFalse(RootCore.isRootId("permission denied"))
        assertFalse(RootCore.isRootId(""))
    }

    @Test fun quotesAnyText() {
        assertEquals("'plain'", RootCore.quote("plain"))
        assertEquals("'it'\\''s'", RootCore.quote("it's"))
        assertEquals("''", RootCore.quote(""))
        assertEquals("'a b; rm -rf /'", RootCore.quote("a b; rm -rf /"))
    }

    @Test fun findsEndMarker() {
        val m = RootCore.marker(42)
        assertTrue(Regex("__HD_END_[0-9a-f]+__").matches(m))
        assertEquals("" to 0, RootCore.endStatus("$m 0", m))
        assertEquals("partial" to 3, RootCore.endStatus("partial$m 3", m))
        assertNull(RootCore.endStatus("ordinary output", m))
        assertNull(RootCore.endStatus("$m x", m))
        assertEquals(RootCore.marker(-1).length, RootCore.marker(Long.MAX_VALUE).length)
    }

    @Test fun validIds() {
        assertTrue(RootCore.validId("keep-alive"))
        assertFalse(RootCore.validId("Keep"))
        assertFalse(RootCore.validId("../x"))
        assertFalse(RootCore.validId(""))
    }

    @Test fun outcomeFromExitStatus() {
        assertTrue(RootCore.Outcome.of(0, "anything").ok)
        assertEquals("timeout", RootCore.Outcome.of(RootCore.TIMEOUT_CODE, "").code)
        assertEquals("no_root", RootCore.Outcome.of(RootCore.NO_SHELL_CODE, "").code)
        val f = RootCore.Outcome.of(1, "a\nb\nc\nd\n")
        assertEquals("failed", f.code)
        assertEquals("b c d", f.detail)
        assertEquals("Exit status 2", RootCore.Outcome.of(2, "").detail)
        assertTrue(RootCore.Outcome.failed("x".repeat(1000)).detail.length <= RootCore.MAX_DETAIL)
    }

    @Test fun everyFeatureHasAValidUniqueId() {
        val ids = RootFeatures.all.map { it.id }
        assertEquals(ids.toSet().size, ids.size)
        assertTrue(ids.all(RootCore::validId))
    }
}

/** [RootShell] against /bin/sh standing in for `su`. */
class RootShellTest {
    private val shell = RootShell(listOf("/bin/sh"))

    @After fun close() = shell.close()

    @Test fun runsCommandsInOneSession() {
        val a = shell.run("echo hello; echo world")
        assertEquals(0, a.code)
        assertEquals("hello\nworld", a.output)
        val b = shell.run("exit 3")
        assertEquals(3, b.code)
        // exit only ended the subshell: the session is still there.
        assertTrue(shell.alive)
        assertEquals("ok", shell.run("echo ok").output)
    }

    @Test fun capturesStderrAndOutputWithoutNewline() {
        val r = shell.run("echo oops >&2; printf tail")
        assertEquals(0, r.code)
        assertEquals("oops\ntail", r.output)
    }

    @Test fun commandsCannotReadTheSessionInput() {
        val r = shell.run("cat; echo after")
        assertEquals("after", r.output)
        assertEquals("next", shell.run("echo next").output)
    }

    @Test fun timesOutAndRecovers() {
        val r = shell.run("sleep 5", timeoutMs = 300)
        assertEquals(RootCore.TIMEOUT_CODE, r.code)
        assertFalse(shell.alive)
        assertEquals("back", shell.run("echo back").output)
    }

    @Test fun aClosedSessionReopensButARetiredOneNeverDoes() {
        assertTrue(shell.run("true").ok)
        shell.close()
        assertEquals("whoever holds the session keeps using it", "ok", shell.run("echo ok").output)
        shell.retire()
        assertEquals("root was turned off: su isn't opened again", RootCore.NO_SHELL_CODE, shell.run("echo ok").code)
        assertFalse(shell.alive)
    }

    @Test fun missingSuIsNoShell() {
        val r = RootShell(listOf("/nonexistent/su")).run("id")
        assertEquals(RootCore.NO_SHELL_CODE, r.code)
        assertEquals("no_root", r.outcome.code)
    }

    @Test fun handlesQuotedArguments() {
        val r = shell.run("printf '%s' ${RootCore.quote("it's \$HOME; `x`")}")
        assertEquals("it's \$HOME; `x`", r.output)
    }
}
