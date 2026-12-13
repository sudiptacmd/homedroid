package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DeploySecretsCoreTest {
    @Test
    fun mergeKeepsMaskedAndEmptyValuesAndSortsKeys() {
        val merged = DeploySecretsCore.merge(
            mapOf("B_KEY" to "old", "A_KEY" to "keep"),
            mapOf("B_KEY" to "***", "C_KEY" to "new", "D_KEY" to ""),
        )
        assertEquals(mapOf("A_KEY" to "keep", "B_KEY" to "old", "C_KEY" to "new", "D_KEY" to ""), merged)
    }

    @Test
    fun mergeRejectsBadNames() {
        assertThrows(IllegalArgumentException::class.java) {
            DeploySecretsCore.merge(emptyMap(), mapOf("bad key" to "x"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeploySecretsCore.merge(emptyMap(), mapOf("9KEY" to "x"))
        }
    }

    @Test
    fun serializeQuotesValuesForTheShell() {
        val text = DeploySecretsCore.serialize(mapOf("PLAIN" to "value", "QUOTED" to "it's here", "EMPTY" to ""))
        assertEquals("PLAIN='value'\nQUOTED='it'\\''s here'\nEMPTY=''\n", text)
    }

    @Test
    fun parseReadsQuotedPlainCommentedAndExportedLines() {
        val env = DeploySecretsCore.parse(
            "# comment\nPLAIN=value\nexport EXPORTED=1\nSINGLE='one'\nDOUBLE=\"two three\"\nEMPTY=''\nBROKEN LINE\n",
        )
        assertEquals(
            mapOf("PLAIN" to "value", "EXPORTED" to "1", "SINGLE" to "one", "DOUBLE" to "two three", "EMPTY" to ""),
            env,
        )
    }

    @Test
    fun parseUndoesTheSerializerQuoting() {
        val env = mapOf("QUOTED" to "it's here", "PLAIN" to "value")
        assertEquals(env, DeploySecretsCore.parse(DeploySecretsCore.serialize(env)))
    }

    @Test
    fun parseReadsWhatTheShellSources() {
        // The file is sourced by /bin/sh: double quotes process \\ and \", single quotes are literal.
        assertEquals("a\\b", DeploySecretsCore.parse("KEY=\"a\\\\b\"")["KEY"])
        assertEquals("a\"b", DeploySecretsCore.parse("KEY=\"a\\\"b\"")["KEY"])
        assertEquals("a\\\\b", DeploySecretsCore.parse("KEY='a\\\\b'")["KEY"])
    }
}
