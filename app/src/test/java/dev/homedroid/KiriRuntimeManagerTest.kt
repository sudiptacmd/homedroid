package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Unit tests for KiriRuntimeManager.
 * Tests runtime detection, start/stop, and status reporting.
 */
class KiriRuntimeManagerTest {

    private lateinit var manager: KiriRuntimeManager
    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        `when`(mockContext.getPackageName).thenReturn("test.app")
        `when`(mockContext.filesDir).thenReturn(java.io.File("/tmp/test"))
        manager = KiriRuntimeManager(mockContext)
    }

    @Test
    fun `isAvailable returns false when no kiri binary`() {
        assertFalse("Should return false when binary not found", manager.isAvailable())
    }

    @Test
    fun `getStatus returns default status when not available`() {
        val status = manager.getStatus()
        assertFalse("Available should be false", status.available)
        assertFalse("Running should be false", status.running)
        assertNull("Version should be null", status.version)
        assertNull("Error should be null initially", status.error)
        assertEquals("Container count should be 0", 0, status.containerCount)
        assertEquals("Running count should be 0", 0, status.runningCount)
    }

    @Test
    fun `start returns false when no binary`() {
        assertFalse("Start should fail without binary", manager.start())
    }

    @Test
    fun `stop returns true when not running`() {
        assertTrue("Stop should succeed when not running", manager.stop())
    }

    @Test
    fun `clearError resets error state`() {
        manager.clearError()
        assertNull("Error should be cleared", manager.getStatus().error)
    }

    @Test
    fun `handleIntent returns false for unknown action`() {
        assertFalse("Unknown action should return false", manager.handleIntent("unknown"))
    }

    @Test
    fun `downloadKiri returns false when not implemented`() {
        assertFalse("Download not implemented should return false", manager.downloadKiri())
    }
}

/**
 * Unit tests for KiriStatus data class.
 */
class KiriStatusTest {

    @Test
    fun `KiriStatus can be created with all fields`() {
        val status = KiriStatus(
            available = true,
            running = true,
            version = "0.1.0",
            uptimeMillis = 1000,
            memoryUsageMb = 15.5,
            containerCount = 3,
            runningCount = 2,
            error = null
        )

        assertTrue(status.available)
        assertTrue(status.running)
        assertEquals("0.1.0", status.version)
        assertEquals(1000, status.uptimeMillis)
        assertEquals(15.5, status.memoryUsageMb, 0.01)
        assertEquals(3, status.containerCount)
        assertEquals(2, status.runningCount)
        assertNull(status.error)
    }

    @Test
    fun `KiriStatus handles error field`() {
        val status = KiriStatus(
            available = true,
            running = false,
            version = null,
            uptimeMillis = 0,
            memoryUsageMb = 0.0,
            containerCount = 0,
            runningCount = 0,
            error = "Binary not found"
        )

        assertFalse(status.running)
        assertEquals("Binary not found", status.error)
    }
}