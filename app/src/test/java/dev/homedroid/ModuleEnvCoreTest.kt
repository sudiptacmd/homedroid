package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ModuleEnvCoreTest {
    private fun expectIllegal(block: () -> Unit): String {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return e.message.orEmpty()
        }
        fail("Expected IllegalArgumentException")
        return ""
    }

    @Test
    fun parseFieldsAcceptsValidSchemaAndOptionalMetadata() {
        val arr = JSONArray()
            .put(
                JSONObject()
                    .put("key", "IGDB_CLIENT_ID")
                    .put("label", "IGDB Client ID")
                    .put("secret", false)
                    .put("hint", "Client ID from Twitch.")
                    .put("url", "https://docs.romm.app/5.5.0/getting-started/metadata-providers/")
                    .put("services", JSONArray().put("api").put("worker")),
            )
            .put(
                JSONObject()
                    .put("key", "STEAMGRIDDB_API_KEY")
                    .put("label", "SteamGridDB API key")
                    .put("secret", true),
            )
        val parsed = ModuleEnvCore.parseFields(arr, setOf("db", "api", "worker", "web"), "romm")
        assertEquals(2, parsed.size)
        assertEquals("IGDB_CLIENT_ID", parsed[0].key)
        assertFalse(parsed[0].secret)
        assertEquals("Client ID from Twitch.", parsed[0].hint)
        assertEquals("https://docs.romm.app/5.5.0/getting-started/metadata-providers/", parsed[0].url)
        assertEquals(listOf("api", "worker"), parsed[0].services)
        assertEquals("STEAMGRIDDB_API_KEY", parsed[1].key)
        assertTrue(parsed[1].secret)
        assertNull(parsed[1].hint)
        assertNull(parsed[1].url)
        assertTrue(parsed[1].services.isEmpty())
    }

    @Test
    fun parseFieldsReturnsEmptyForNull() {
        assertTrue(ModuleEnvCore.parseFields(null).isEmpty())
    }

    @Test
    fun parseFieldsRejectsReservedAndInvalidKeys() {
        val badKeys = listOf(
            "", "lower_case", "1START", "BAD-KEY", "A=B", "PATH", "HOME", "SHELL",
            "LD_PRELOAD", "LD_LIBRARY_PATH", "DYLD_INSERT_LIBRARIES",
            "PROOT_LOADER", "HOMEDROID_TERMINAL_TOKEN", "PYTHONPATH", "LC_ALL",
            "NODE_OPTIONS", "HTTP_PROXY", "OPENSSL_CONF", "A".repeat(129),
        )
        for (k in badKeys) {
            assertFalse("expected invalid key: $k", ModuleEnvCore.isValidKey(k))
            val arr = JSONArray().put(JSONObject().put("key", k).put("label", "Bad").put("secret", true))
            expectIllegal { ModuleEnvCore.parseFields(arr) }
        }
    }

    @Test
    fun parseFieldsRejectsDuplicatesBadTypesUrlsAndUnknownServices() {
        // Duplicate key
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray()
                    .put(JSONObject().put("key", "FOO_KEY").put("label", "A").put("secret", true))
                    .put(JSONObject().put("key", "FOO_KEY").put("label", "B").put("secret", true)),
            )
        }
        // Non-boolean secret
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray().put(JSONObject().put("key", "FOO_KEY").put("label", "A").put("secret", "true")),
            )
        }
        // Missing secret
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray().put(JSONObject().put("key", "FOO_KEY").put("label", "A")),
            )
        }
        // HTTP URL rejected
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray().put(
                    JSONObject().put("key", "FOO_KEY").put("label", "A").put("secret", false).put("url", "http://example.com"),
                ),
            )
        }
        // Label with control char
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray().put(JSONObject().put("key", "FOO_KEY").put("label", "Bad\nLabel").put("secret", false)),
            )
        }
        // Unknown service
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray().put(
                    JSONObject().put("key", "FOO_KEY").put("label", "A").put("secret", false)
                        .put("services", JSONArray().put("nope")),
                ),
                serviceNames = setOf("api", "worker"),
            )
        }
        // Empty services array
        expectIllegal {
            ModuleEnvCore.parseFields(
                JSONArray().put(
                    JSONObject().put("key", "FOO_KEY").put("label", "A").put("secret", false)
                        .put("services", JSONArray()),
                ),
            )
        }
        // Too many fields
        val tooMany = JSONArray()
        repeat(ModuleEnvCore.MAX_FIELDS + 1) { i ->
            tooMany.put(JSONObject().put("key", "KEY_$i").put("label", "Key $i").put("secret", true))
        }
        expectIllegal { ModuleEnvCore.parseFields(tooMany) }
    }

    @Test
    fun validateValueRejectsControlCharsAndLongValuesWithoutLeaking() {
        assertEquals("abc-123!@#", ModuleEnvCore.validateValue("API_KEY", "abc-123!@#"))
        val badValues = listOf(
            "super-secret\nline2",
            "super-secret\rline2",
            "super-secret\u0000nul",
            "super-secret\u001besc",
            "super-secret\u007fdel",
            "super-secret-" + "x".repeat(ModuleEnvCore.MAX_VALUE_LEN),
        )
        for (bad in badValues) {
            val msg = expectIllegal { ModuleEnvCore.validateValue("API_KEY", bad) }
            assertFalse("error leaked secret value", msg.contains("super-secret"))
            assertTrue(msg.contains("API_KEY"))
        }
    }

    @Test
    fun parseUpdateHandlesSetKeepClearAndValidation() {
        val fields = listOf(
            ModuleEnvCore.EnvField("KEY_B", "Key B", secret = true),
            ModuleEnvCore.EnvField("KEY_A", "Key A", secret = false),
            ModuleEnvCore.EnvField("KEY_C", "Key C", secret = true),
            ModuleEnvCore.EnvField("KEY_D", "Key D", secret = true),
        )
        val plan = ModuleEnvCore.parseUpdate(
            fields,
            JSONObject()
                .put("values", JSONObject().put("KEY_B", "val-b").put("KEY_A", "").put("KEY_C", JSONObject.NULL))
                .put("clear", JSONArray().put("KEY_D")),
        )
        // Sorted deterministic keys; empty/null move to toClear; omitted keys stay untouched.
        assertEquals(mapOf("KEY_B" to "val-b"), plan.toSet)
        assertEquals(setOf("KEY_A", "KEY_C", "KEY_D"), plan.toClear)

        // Unknown key in values
        expectIllegal {
            ModuleEnvCore.parseUpdate(fields, JSONObject().put("values", JSONObject().put("LD_PRELOAD", "/x.so")))
        }
        // Unknown key in clear
        expectIllegal {
            ModuleEnvCore.parseUpdate(fields, JSONObject().put("clear", JSONArray().put("UNKNOWN_KEY")))
        }
        // Non-string value
        expectIllegal {
            ModuleEnvCore.parseUpdate(fields, JSONObject().put("values", JSONObject().put("KEY_A", 123)))
        }
        // Conflict between set and clear
        expectIllegal {
            ModuleEnvCore.parseUpdate(
                fields,
                JSONObject()
                    .put("values", JSONObject().put("KEY_B", "val-b"))
                    .put("clear", JSONArray().put("KEY_B")),
            )
        }
        // Malformed containers
        expectIllegal { ModuleEnvCore.parseUpdate(fields, JSONObject().put("values", "bad")) }
        expectIllegal { ModuleEnvCore.parseUpdate(fields, JSONObject().put("clear", "KEY_A")) }
    }

    @Test
    fun mergeServiceEnvIsDeterministicScopedAndNeverOverridesBaseEnv() {
        val fields = listOf(
            ModuleEnvCore.EnvField("Z_KEY", "Z", secret = true, services = listOf("api", "worker")),
            ModuleEnvCore.EnvField("A_KEY", "A", secret = false, services = listOf("api", "worker")),
            ModuleEnvCore.EnvField("MANAGED_KEY", "M", secret = false),
            ModuleEnvCore.EnvField("GLOBAL_KEY", "G", secret = true),
        )
        val configured1 = linkedMapOf(
            "Z_KEY" to "z-val",
            "A_KEY" to "a-val",
            "MANAGED_KEY" to "user-override",
            "GLOBAL_KEY" to "global-val",
            "EXTRA_UNDECLARED" to "skip-me",
        )
        val configured2 = linkedMapOf(
            "GLOBAL_KEY" to "global-val",
            "A_KEY" to "a-val",
            "Z_KEY" to "z-val",
        )
        val base = linkedMapOf("MANAGED_KEY" to "catalog-val", "DB_HOST" to "127.0.0.1")

        val apiEnv1 = ModuleEnvCore.mergeServiceEnv(base, fields, "api", configured1)
        val apiEnv2 = ModuleEnvCore.mergeServiceEnv(base, fields, "api", configured2)
        assertEquals(apiEnv1, apiEnv2)
        assertEquals(listOf("A_KEY", "GLOBAL_KEY", "Z_KEY", "MANAGED_KEY", "DB_HOST"), apiEnv1.keys.toList())
        assertEquals("catalog-val", apiEnv1["MANAGED_KEY"])
        assertEquals("a-val", apiEnv1["A_KEY"])
        assertEquals("z-val", apiEnv1["Z_KEY"])
        assertFalse("EXTRA_UNDECLARED" in apiEnv1)

        // Worker receives scoped keys too
        val workerEnv = ModuleEnvCore.mergeServiceEnv(base, fields, "worker", configured1)
        assertEquals("a-val", workerEnv["A_KEY"])
        assertEquals("z-val", workerEnv["Z_KEY"])

        // DB does NOT receive api/worker-scoped keys, only global unscoped ones
        val dbEnv = ModuleEnvCore.mergeServiceEnv(base, fields, "db", configured1)
        assertFalse("A_KEY" in dbEnv)
        assertFalse("Z_KEY" in dbEnv)
        assertEquals("global-val", dbEnv["GLOBAL_KEY"])
        assertEquals("catalog-val", dbEnv["MANAGED_KEY"])

        // Corrupted value with newline is skipped safely
        val corrupted = ModuleEnvCore.mergeServiceEnv(base, fields, "api", mapOf("A_KEY" to "bad\nval"))
        assertFalse("A_KEY" in corrupted)
    }

    @Test
    fun toApiJsonRedactsValuesAndStorageKeyValidatesInputs() {
        val fields = listOf(
            ModuleEnvCore.EnvField("IGDB_CLIENT_ID", "IGDB Client ID", secret = false, hint = "Twitch ID", url = "https://example.com"),
            ModuleEnvCore.EnvField("IGDB_CLIENT_SECRET", "IGDB Client Secret", secret = true),
        )
        val arr = ModuleEnvCore.toApiJson(fields) { it.key == "IGDB_CLIENT_SECRET" }
        assertEquals(2, arr.length())
        val first = arr.getJSONObject(0)
        assertEquals("IGDB_CLIENT_ID", first.getString("key"))
        assertEquals(false, first.getBoolean("secret"))
        assertEquals(false, first.getBoolean("configured"))
        assertEquals("Twitch ID", first.getString("hint"))
        assertEquals("https://example.com", first.getString("url"))
        assertFalse(first.has("value"))

        val second = arr.getJSONObject(1)
        assertEquals("IGDB_CLIENT_SECRET", second.getString("key"))
        assertEquals(true, second.getBoolean("secret"))
        assertEquals(true, second.getBoolean("configured"))
        assertFalse(second.has("value"))

        assertEquals("mod_env.romm.IGDB_CLIENT_SECRET", ModuleEnvCore.storageKey("romm", "IGDB_CLIENT_SECRET"))
        expectIllegal { ModuleEnvCore.storageKey("../bad", "IGDB_CLIENT_ID") }
        expectIllegal { ModuleEnvCore.storageKey("romm", "LD_PRELOAD") }
    }
}
