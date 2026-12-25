package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CaptureStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir by lazy { tmp.newFolder("camera") }
    private fun file(name: String, parent: File = dir) = File(parent, name).apply { writeText("x") }

    @Test fun deletesOnlyTheNamedCapture() {
        val photo = file("1790000000000-ab.jpg")
        val others = listOf(file("1790000000001-cd.mp4"), file("1790000000002-ef.wav"))
        assertEquals(photo, CaptureStore.find(dir, photo.name))
        assertTrue(CaptureStore.delete(dir, photo.name))
        assertFalse(photo.exists())
        assertTrue(others.all { it.exists() })
        assertFalse("already gone", CaptureStore.delete(dir, photo.name))
    }

    @Test fun refusesAnythingThatIsNotACompletedCapture() {
        val kept = listOf(file("1790000000000-ab.mp4.partial"), file("notes.txt"), file("1790000000000-ab.jpg", tmp.root))
        for (name in kept.map { it.name } + listOf("../1790000000000-ab.jpg", "..", "", kept[2].path)) {
            assertNull(name, CaptureStore.find(dir, name))
            assertFalse(name, CaptureStore.delete(dir, name))
        }
        assertTrue(kept.all { it.exists() })
        File(dir, "1790000000003-ab.jpg").mkdir()
        assertNull("a folder", CaptureStore.find(dir, "1790000000003-ab.jpg"))
    }
}
