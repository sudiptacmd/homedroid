package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KiwixCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun parsesOpdsXmlAndStripsMeta4Suffix() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <totalResults>398</totalResults>
              <entry>
                <id>urn:uuid:57a87fa2</id>
                <title>FreecodeCamp JavaScript</title>
                <updated>2026-10-13T00:00:00Z</updated>
                <summary>Cursos JavaScript</summary>
                <language>por</language>
                <link type="text/html" href="https://browse.library.kiwix.org/content/fcc" />
                <link rel="http://opds-spec.org/acquisition/open-access" type="application/x-zim"
                      href="https://lb.download.kiwix.org/zim/freecodecamp/freecodecamp_pt_js_2026-10.zim.meta4"
                      length="10868736" />
              </entry>
              <entry>
                <id>urn:uuid:bad-host</id>
                <title>Untrusted mirror</title>
                <link type="application/x-zim" href="https://evil.example.com/foo.zim" length="100" />
              </entry>
            </feed>
        """.trimIndent()

        val result = KiwixCore.parseCatalogXml(xml)
        assertEquals(398, result.totalResults)
        assertEquals(1, result.entries.size)
        val entry = result.entries.single()
        assertEquals("FreecodeCamp JavaScript", entry.title)
        assertEquals("Cursos JavaScript", entry.summary)
        assertEquals("por", entry.language)
        assertEquals("2026-10-13", entry.updated)
        assertEquals(10868736L, entry.sizeBytes)
        assertEquals("https://lb.download.kiwix.org/zim/freecodecamp/freecodecamp_pt_js_2026-10.zim", entry.url)
        assertEquals("freecodecamp_pt_js_2026-10.zim", entry.filename)
    }

    @Test fun buildsCatalogUrlWithQueryAndLanguage() {
        assertEquals(
            "https://library.kiwix.org/catalog/v2/entries?count=30&lang=por&q=wikipedia+mini",
            KiwixCore.buildCatalogUrl("wikipedia mini", "POR")
        )
        assertEquals(
            "https://library.kiwix.org/catalog/v2/entries?count=50",
            KiwixCore.buildCatalogUrl("", "all", count = 999)
        )
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.buildCatalogUrl("wiki", "../etc")
        }
    }

    @Test fun validatesDownloadUrlsAndFilenames() {
        assertEquals(
            "https://download.kiwix.org/zim/wikipedia/wikipedia_pt_all_mini_2026-09.zim",
            KiwixCore.validateDownloadUrl("https://download.kiwix.org/zim/wikipedia/wikipedia_pt_all_mini_2026-09.zim.meta4")
        )
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.validateDownloadUrl("http://download.kiwix.org/zim/test.zim")
        }
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.validateDownloadUrl("https://notkiwix.org/zim/test.zim")
        }
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.validateDownloadUrl("https://download.kiwix.org/zim/test.tar.gz")
        }
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.validateFilename("../escape.zim")
        }
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.validateFilename("notes.txt")
        }

        val req = KiwixCore.parseDownloadRequest(
            JSONObject()
                .put("url", "https://lb.download.kiwix.org/zim/other/wikimed_pt_2026-08.zim.meta4")
                .put("title", "WikiMed PT")
        )
        assertEquals("wikimed_pt_2026-08.zim", req.filename)
        assertEquals("WikiMed PT", req.title)
        assertEquals("https://lb.download.kiwix.org/zim/other/wikimed_pt_2026-08.zim", req.url)

        val batch = KiwixCore.parseBatchDownloadRequest(
            JSONObject().put(
                "items",
                org.json.JSONArray()
                    .put(JSONObject().put("url", "https://lb.download.kiwix.org/zim/a/one.zim.meta4").put("title", "One"))
                    .put(JSONObject().put("url", "https://lb.download.kiwix.org/zim/a/one.zim").put("title", "One dup"))
                    .put(JSONObject().put("url", "https://lb.download.kiwix.org/zim/b/two.zim").put("title", "Two"))
            )
        )
        assertEquals(listOf("one.zim", "two.zim"), batch.map { it.filename })
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.parseBatchDownloadRequest(JSONObject().put("items", org.json.JSONArray()))
        }
    }

    @Test fun listsAndDeletesOnlyZimFilesInsideLibraryDir() {
        val dir = tmp.newFolder("kiwix")
        File(dir, "b.zim").writeBytes(ByteArray(120))
        File(dir, "a.zim").writeBytes(ByteArray(40))
        File(dir, "partial.zim.part").writeBytes(ByteArray(999))
        File(dir, "readme.txt").writeText("ignore")

        val files = KiwixCore.listLocalFiles(dir)
        assertEquals(listOf("a.zim", "b.zim"), files.map { it.name })
        assertEquals(listOf(40L, 120L), files.map { it.sizeBytes })

        val deleted = KiwixCore.deleteLocalFile(dir, "a.zim")
        assertEquals("a.zim", deleted.name)
        assertEquals(listOf("b.zim"), KiwixCore.listLocalFiles(dir).map { it.name })

        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.deleteLocalFile(dir, "missing.zim")
        }
        assertThrows(IllegalArgumentException::class.java) {
            KiwixCore.deleteLocalFile(dir, "../outside.zim")
        }
    }
}
