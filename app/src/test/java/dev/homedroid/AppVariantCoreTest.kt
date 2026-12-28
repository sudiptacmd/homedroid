package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppVariantCoreTest {
    @Test fun mapsNativeLibDirNamesToRegistryArches() {
        assertEquals("arm64", AppVariantCore.archForNativeLibDir("arm64"))
        assertEquals("arm", AppVariantCore.archForNativeLibDir("arm"))
        assertEquals("amd64", AppVariantCore.archForNativeLibDir("x86_64"))
        assertNull(AppVariantCore.archForNativeLibDir("x86"))
        assertNull(AppVariantCore.archForNativeLibDir(""))
    }

    @Test fun leavesBaseEntryIntactWhenNoMatchingVariantExists() {
        val base = JSONObject("""{"id":"app","size":"10 MB","variants":{"arm":{"size":"20 MB"}}}""")
        assertSame(base, AppVariantCore.resolveCatalogEntry(base, null))
        assertSame(base, AppVariantCore.resolveCatalogEntry(base, "arm64"))

        val plain = JSONObject("""{"id":"plain","size":"5 MB"}""")
        assertSame(plain, AppVariantCore.resolveCatalogEntry(plain, "arm"))
    }

    @Test fun mergesVariantOverridesWithoutMutatingBaseObject() {
        val base = JSONObject(
            """
            {
              "id": "homeassistant",
              "port": 8123,
              "install": "uv pip install homeassistant",
              "update": {"kind": "pypi", "package": "homeassistant", "venv": "/opt/homeassistant"},
              "variants": {
                "arm": {
                  "install": "true",
                  "images": {"server": "ghcr.io/home-assistant/home-assistant:2025.11.3"},
                  "update": {"kind": "oci"}
                }
              }
            }
            """.trimIndent(),
        )
        val resolved = AppVariantCore.resolveCatalogEntry(base, "arm")
        assertNotSame(base, resolved)
        assertEquals(8123, resolved.getInt("port"))
        assertEquals("true", resolved.getString("install"))
        assertEquals("oci", resolved.getJSONObject("update").getString("kind"))
        assertEquals(
            "ghcr.io/home-assistant/home-assistant:2025.11.3",
            resolved.getJSONObject("images").getString("server"),
        )
        // Base object stays untouched.
        assertEquals("uv pip install homeassistant", base.getString("install"))
        assertEquals("pypi", base.getJSONObject("update").getString("kind"))
        assertFalse(base.has("images"))
    }
}
