package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProtomapsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun parsesLatestPlanetBuildUrl() {
        val json = """
            [
              {"key": "20261208.pmtiles", "size": 140000000000},
              {"key": "20261209.pmtiles", "size": 140300000000}
            ]
        """.trimIndent()
        assertEquals("https://build.protomaps.com/20261209.pmtiles", ProtomapsCore.parseBuildsJson(json))
        assertThrows(IllegalStateException::class.java) {
            ProtomapsCore.parseBuildsJson("""[{"key": "../evil.pmtiles"}]""")
        }
    }

    @Test fun parsesNominatimCountriesStatesAndCities() {
        val json = """
            [
              {"place_id": 1, "name": "São Paulo", "display_name": "São Paulo, Região Sudeste, Brasil", "addresstype": "municipality", "boundingbox": ["-24.0079", "-23.3577", "-46.8262", "-46.3650"]},
              {"place_id": 2, "name": "São Paulo", "display_name": "São Paulo, Região Sudeste, Brasil", "addresstype": "state", "boundingbox": ["-25.4895", "-19.7823", "-53.1090", "-44.1613"]},
              {"place_id": 3, "name": "Brasil", "display_name": "Brasil", "addresstype": "country", "boundingbox": ["-33.7511", "5.2718", "-73.9872", "-34.7929"]}
            ]
        """.trimIndent()

        val all = ProtomapsCore.parseNominatimJson(json)
        assertEquals(3, all.size)
        assertEquals("city", all[0].kind)
        assertEquals("sao-paulo.pmtiles", all[0].filename)
        assertEquals(14, all[0].maxZoom)
        assertEquals("state", all[1].kind)
        assertEquals("sao-paulo-state.pmtiles", all[1].filename)
        assertEquals(11, all[1].maxZoom)
        assertEquals("country", all[2].kind)
        assertEquals("brasil.pmtiles", all[2].filename)
        assertEquals(10, all[2].maxZoom)

        val onlyCities = ProtomapsCore.parseNominatimJson(json, kindFilter = "city")
        assertEquals(listOf("sao-paulo.pmtiles"), onlyCities.map { it.filename })
    }

    @Test fun validatesBatchExtractRequestsAndBboxes() {
        val batch = ProtomapsCore.parseBatchExtractRequest(
            JSONObject().put(
                "items",
                JSONArray()
                    .put(JSONObject().put("title", "São Paulo").put("filename", "sao-paulo.pmtiles").put("bbox", "-46.82,-24.01,-46.36,-23.35").put("maxZoom", 14))
                    .put(JSONObject().put("title", "Dup").put("filename", "sao-paulo.pmtiles").put("bbox", "-46.82,-24.01,-46.36,-23.35").put("maxZoom", 14))
                    .put(JSONObject().put("title", "Lisboa").put("filename", "lisboa.pmtiles").put("bbox", "-9.23,38.69,-9.09,38.80").put("maxZoom", 14))
            )
        )
        assertEquals(listOf("sao-paulo.pmtiles", "lisboa.pmtiles"), batch.map { it.filename })

        assertThrows(IllegalArgumentException::class.java) {
            ProtomapsCore.parseBatchExtractRequest(JSONObject().put("items", JSONArray()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProtomapsCore.parseBbox("10,10,5,20") // east <= west
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProtomapsCore.validateFilename("../escape.pmtiles")
        }
    }

    @Test fun listsAndDeletesOnlyPmtilesFiles() {
        val dir = tmp.newFolder("protomaps")
        File(dir, "brasil.pmtiles").writeBytes(ByteArray(200))
        File(dir, "sao-paulo.pmtiles.part").writeBytes(ByteArray(999))
        File(dir, "notes.txt").writeText("ignore")

        val files = ProtomapsCore.listLocalFiles(dir)
        assertEquals(listOf("brasil.pmtiles"), files.map { it.name })

        val deleted = ProtomapsCore.deleteLocalFile(dir, "brasil.pmtiles")
        assertEquals("brasil.pmtiles", deleted.name)
        assertTrue(ProtomapsCore.listLocalFiles(dir).isEmpty())

        assertThrows(IllegalArgumentException::class.java) {
            ProtomapsCore.deleteLocalFile(dir, "../outside.pmtiles")
        }
    }
}
