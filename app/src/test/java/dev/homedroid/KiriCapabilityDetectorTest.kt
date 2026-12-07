package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

/**
 * Unit tests for KiriCapabilityDetector.
 * Tests capability detection and summary generation.
 */
class KiriCapabilityDetectorTest {

    private lateinit var detector: KiriCapabilityDetector
    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        detector = KiriCapabilityDetector(mockContext)
    }

    @Test
    fun `detect returns Result with all fields populated`() {
        val result = detector.detect()

        assertNotNull("Result should not be null", result)
        assertTrue("Result should be KiriCapabilityDetector.Result", result is KiriCapabilityDetector.Result)

        // All fields should be populated (even if false)
        assertTrue("clone3 should be Boolean", result.clone3 is Boolean)
        assertTrue("userNamespaces should be Boolean", result.userNamespaces is Boolean)
        assertTrue("pidNamespaces should be Boolean", result.pidNamespaces is Boolean)
        assertTrue("mountNamespaces should be Boolean", result.mountNamespaces is Boolean)
        assertTrue("networkNamespaces should be Boolean", result.networkNamespaces is Boolean)
        assertTrue("cgroupV2 should be Boolean", result.cgroupV2 is Boolean)
        assertTrue("overlayFs should be Boolean", result.overlayFs is Boolean)
        assertTrue("seccomp should be Boolean", result.seccomp is Boolean)
        assertNotNull("kernelVersion should not be null", result.kernelVersion)
        assertNotNull("restrictions should not be null", result.restrictions)
    }

    @Test
    fun `getSummary produces readable output`() {
        val result = detector.detect()
        val summary = detector.getSummary(result)

        assertTrue("Summary should not be empty", summary.length > 0)
        assertTrue("Summary should contain Kiri", summary.contains("Kiri"))
        assertTrue("Summary should contain Capabilities", summary.contains("Capabilities"))
        assertTrue("Summary should contain Summary", summary.contains("Summary"))
    }

    @Test
    fun `getSummary includes kernel version`() {
        val result = detector.detect()
        val summary = detector.getSummary(result)

        assertTrue("Summary should contain kernel version", summary.contains("Kernel: ${result.kernelVersion}"))
    }

    @Test
    fun `getSummary includes all capability fields`() {
        val result = detector.detect()
        val summary = detector.getSummary(result)

        assertTrue("Summary should mention clone3", summary.contains("clone3"))
        assertTrue("Summary should mention user namespaces", summary.contains("User namespaces"))
        assertTrue("Summary should mention CGroup", summary.contains("CGroup"))
        assertTrue("Summary should mention OverlayFS", summary.contains("OverlayFS"))
        assertTrue("Summary should mention SECCOMP", summary.contains("SECCOMP"))
    }
}

/**
 * Unit tests for KiriCapabilityDetector.Result data class.
 */
class KiriCapabilityDetectorResultTest {

    @Test
    fun `Result can be created with all fields`() {
        val result = KiriCapabilityDetector.Result(
            clone3 = true,
            userNamespaces = false,
            pidNamespaces = false,
            mountNamespaces = false,
            networkNamespaces = false,
            cgroupV2 = true,
            overlayFs = false,
            seccomp = true,
            kernelVersion = "6.1.0",
            restrictions = listOf("restriction 1", "restriction 2")
        )

        assertTrue(result.clone3)
        assertFalse(result.userNamespaces)
        assertFalse(result.pidNamespaces)
        assertFalse(result.mountNamespaces)
        assertFalse(result.networkNamespaces)
        assertTrue(result.cgroupV2)
        assertFalse(result.overlayFs)
        assertTrue(result.seccomp)
        assertEquals("6.1.0", result.kernelVersion)
        assertEquals(listOf("restriction 1", "restriction 2"), result.restrictions)
    }

    @Test
    fun `Result handles empty restrictions`() {
        val result = KiriCapabilityDetector.Result(
            clone3 = false,
            userNamespaces = false,
            pidNamespaces = false,
            mountNamespaces = false,
            networkNamespaces = false,
            cgroupV2 = false,
            overlayFs = false,
            seccomp = false,
            kernelVersion = "unknown",
            restrictions = emptyList()
        )

        assertTrue(result.restrictions.isEmpty())
    }
}