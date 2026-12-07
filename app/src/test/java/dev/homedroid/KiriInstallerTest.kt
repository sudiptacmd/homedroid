package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Unit tests for KiriInstaller.
 */
class KiriInstallerTest {

    private lateinit var installer: KiriInstaller
    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        `when`(mockContext.filesDir).thenReturn(java.io.File("/tmp/kiri-install-test"))
        installer = KiriInstaller(mockContext)
    }

    @Test
    fun `installer initializes with correct default state`() {
        val status = installer.getStatus()
        assertEquals("NOT_INSTALLED", status.getString("state"))
        assertFalse(status.getBoolean("binaryExists"))
    }

    @Test
    fun `getCurrentState returns initial state`() {
        assertEquals(KiriInstaller.InstallState.NOT_INSTALLED, installer.getCurrentState())
    }

    @Test
    fun `CompatibilityResult toJson works`() {
        val result = KiriInstaller.CompatibilityResult(
            supported = true,
            cpuArchitecture = "aarch64",
            kernelVersion = "5.10.0",
            hasClone3 = true,
            hasUserNamespaces = true,
            hasCgroupV2 = true,
            hasOverlayFS = true,
            freeSpaceMB = 1024,
            totalRamMB = 4096,
            isRooted = false,
            selinuxStatus = "Enforcing",
            warnings = listOf("Low RAM"),
            errors = emptyList()
        )

        val json = result.toJson()
        assertTrue(json.getBoolean("supported"))
        assertEquals("aarch64", json.getString("cpuArchitecture"))
        assertEquals("5.10.0", json.getString("kernelVersion"))
        assertTrue(json.getBoolean("hasClone3"))
        assertTrue(json.getBoolean("hasUserNamespaces"))
        assertEquals(1, json.getJSONArray("warnings").length())
        assertEquals(0, json.getJSONArray("errors").length())
    }

    @Test
    fun `InstallProgress toJson works`() {
        val progress = KiriInstaller.InstallProgress(
            state = KiriInstaller.InstallState.DOWNLOADING_BINARY,
            message = "Downloading...",
            progressPercent = 40,
            details = "Downloading from GitHub",
            error = null
        )

        // InstallProgress doesn't have toJson but we can verify fields
        assertEquals(KiriInstaller.InstallState.DOWNLOADING_BINARY, progress.state)
        assertEquals("Downloading...", progress.message)
        assertEquals(40, progress.progressPercent)
        assertEquals("Downloading from GitHub", progress.details)
        assertNull(progress.error)
    }

    @Test
    fun `InstallState enum has all expected values`() {
        val states = KiriInstaller.InstallState.values()
        val expected = setOf(
            "NOT_INSTALLED", "CHECKING_COMPATIBILITY", "UNSUPPORTED",
            "DOWNLOADING_BINARY", "VERIFYING_BINARY", "INITIALIZING_DAEMON",
            "STARTING_DAEMON", "VALIDATING_API", "RUNNING", "DEGRADED", "FAILED", "STOPPED"
        )
        val actual = states.map { it.name }.toSet()
        assertEquals(expected, actual)
    }

    @Test
    fun `InstallProgress captures error state`() {
        val progress = KiriInstaller.InstallProgress(
            state = KiriInstaller.InstallState.FAILED,
            message = "Installation failed",
            progressPercent = 0,
            details = "Download failed",
            error = "Network timeout"
        )

        assertEquals(KiriInstaller.InstallState.FAILED, progress.state)
        assertEquals("Network timeout", progress.error)
    }
}