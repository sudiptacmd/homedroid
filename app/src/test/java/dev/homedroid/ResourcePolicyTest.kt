package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

/**
 * Unit tests for ResourcePolicy and ResourceMonitor components.
 */
class ResourcePolicyTest {

    @Test
    fun `ResourcePolicy systemDefault has correct defaults`() {
        val policy = ResourcePolicy.systemDefault()

        assertEquals(0L, policy.maxCpuMillis)
        assertEquals(0L, policy.maxMemoryBytes)
        assertEquals(0L, policy.maxStorageBytes)
        assertEquals(80.0, policy.cpuWarningPercent, 0.01)
        assertEquals(95.0, policy.cpuCriticalPercent, 0.01)
        assertEquals(80.0, policy.memoryWarningPercent, 0.01)
        assertEquals(95.0, policy.memoryCriticalPercent, 0.01)
        assertEquals(80.0, policy.storageWarningPercent, 0.01)
        assertEquals(95.0, policy.storageCriticalPercent, 0.01)
        assertEquals(45.0, policy.tempWarningCelsius, 0.01)
        assertEquals(55.0, policy.tempCriticalCelsius, 0.01)
        assertEquals(20, policy.batteryWarningPercent)
        assertEquals(10, policy.batteryCriticalPercent)
        assertEquals("notify", policy.warningAction)
        assertEquals("throttle", policy.criticalAction)
        assertTrue(policy.enforceLimits)
        assertEquals(30, policy.monitoringIntervalSec)
        assertEquals(3, policy.violationCountBeforeAction)
        assertTrue(policy.enabled)
    }

    @Test
    fun `ResourcePolicy userDefault has user limits`() {
        val policy = ResourcePolicy.userDefault()

        assertEquals(50000L, policy.maxCpuMillis)
        assertEquals(512L * 1024 * 1024, policy.maxMemoryBytes)
        assertEquals(2L * 1024 * 1024 * 1024, policy.maxStorageBytes)
        assertEquals(70.0, policy.cpuWarningPercent, 0.01)
        assertEquals(90.0, policy.cpuCriticalPercent, 0.01)
        assertEquals(70.0, policy.memoryWarningPercent, 0.01)
        assertEquals(90.0, policy.memoryCriticalPercent, 0.01)
    }

    @Test
    fun `ResourcePolicy containerDefault has strict limits`() {
        val policy = ResourcePolicy.containerDefault()

        assertEquals(25000L, policy.maxCpuMillis)
        assertEquals(256L * 1024 * 1024, policy.maxMemoryBytes)
        assertEquals(1L * 1024 * 1024 * 1024, policy.maxStorageBytes)
        assertEquals("throttle", policy.warningAction)
        assertEquals("stop", policy.criticalAction)
        assertEquals(15, policy.monitoringIntervalSec)
        assertEquals(2, policy.violationCountBeforeAction)
    }

    @Test
    fun `ResourcePolicy toJson works`() {
        val policy = ResourcePolicy(
            maxCpuMillis = 100000,
            maxMemoryBytes = 1024 * 1024 * 1024,
            cpuWarningPercent = 75.0,
            cpuCriticalPercent = 90.0
        )

        val json = policy.toJson()
        assertEquals(100000L, json.getLong("maxCpuMillis"))
        assertEquals(1024L * 1024 * 1024, json.getLong("maxMemoryBytes"))
        assertEquals(75.0, json.getDouble("cpuWarningPercent"), 0.01)
        assertEquals(90.0, json.getDouble("cpuCriticalPercent"), 0.01)
        assertEquals("notify", json.getString("warningAction"))
        assertEquals("throttle", json.getString("criticalAction"))
    }

    @Test
    fun `ResourcePolicy fromJson works`() {
        val json = org.json.JSONObject()
            .put("maxCpuMillis", 50000L)
            .put("maxMemoryBytes", 1024L * 1024 * 1024)
            .put("cpuWarningPercent", 70.0)
            .put("warningAction", "throttle")

        val policy = ResourcePolicy.fromJson(json)

        assertEquals(50000L, policy.maxCpuMillis)
        assertEquals(1024L * 1024 * 1024, policy.maxMemoryBytes)
        assertEquals(70.0, policy.cpuWarningPercent, 0.01)
        assertEquals("throttle", policy.warningAction)
        // Defaults should be used for missing fields
        assertEquals(0L, policy.maxStorageBytes)
        assertEquals(80.0, policy.cpuCriticalPercent, 0.01)
    }

    @Test
    fun `ServiceResourceSnapshot checkWarnings detects CPU warning`() {
        val policy = ResourcePolicy(
            cpuWarningPercent = 80.0,
            cpuCriticalPercent = 95.0
        )

        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            cpuPercent = 85.0
        )

        val violations = snapshot.checkWarnings(policy)
        assertTrue("Should detect CPU warning", violations.any { it.type == ResourcePolicy.ViolationType.CPU_WARNING })
        assertEquals(85.0, violations.first().currentValue, 0.01)
        assertEquals(80.0, violations.first().threshold, 0.01)
    }

    @Test
    fun `ServiceResourceSnapshot checkWarnings detects CPU critical`() {
        val policy = ResourcePolicy(
            cpuCriticalPercent = 95.0
        )

        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            cpuPercent = 97.0
        )

        val violations = snapshot.checkWarnings(policy)
        assertTrue("Should detect CPU critical", violations.any { it.type == ResourcePolicy.ViolationType.CPU_CRITICAL })
    }

    @Test
    fun `ServiceResourceSnapshot checkWarnings detects memory warning`() {
        val policy = ResourcePolicy(
            maxMemoryBytes = 1024 * 1024 * 1024, // 1 GB
            memoryWarningPercent = 80.0,
            memoryCriticalPercent = 95.0
        )

        // 900 MB = ~88% of 1 GB
        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            memoryBytes = 900L * 1024 * 1024
        )

        val violations = snapshot.checkWarnings(policy)
        assertTrue("Should detect memory warning", violations.any { it.type == ResourcePolicy.ViolationType.MEMORY_WARNING })
    }

    @Test
    fun `ServiceResourceSnapshot checkWarnings detects storage warning`() {
        val policy = ResourcePolicy(
            maxStorageBytes = 10L * 1024 * 1024 * 1024, // 10 GB
            storageWarningPercent = 80.0,
            storageCriticalPercent = 95.0
        )

        // 9 GB = 90% of 10 GB
        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            storageBytes = 9L * 1024 * 1024 * 1024
        )

        val violations = snapshot.checkWarnings(policy)
        assertTrue("Should detect storage warning", violations.any { it.type == ResourcePolicy.ViolationType.STORAGE_WARNING })
    }

    @Test
    fun `ServiceResourceSnapshot checkWarnings detects temperature warning`() {
        val policy = ResourcePolicy(
            tempWarningCelsius = 45.0,
            tempCriticalCelsius = 55.0
        )

        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            temperatureCelsius = 48.0
        )

        val violations = snapshot.checkWarnings(policy)
        assertTrue("Should detect temp warning", violations.any { it.type == ResourcePolicy.ViolationType.TEMP_WARNING })
    }

    @Test
    fun `ServiceResourceSnapshot checkLimits detects CPU limit exceeded`() {
        val policy = ResourcePolicy(
            maxCpuMillis = 50000 // 50% of one core
        )

        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            cpuMillis = 60000 // Exceeds 50000
        )

        val violations = snapshot.checkLimits(policy)
        assertTrue("Should detect CPU limit exceeded", violations.any { it.type == ResourcePolicy.ViolationType.CPU_CRITICAL })
    }

    @Test
    fun `ServiceResourceSnapshot checkLimits detects memory limit exceeded`() {
        val policy = ResourcePolicy(
            maxMemoryBytes = 512L * 1024 * 1024 // 512 MB
        )

        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            memoryBytes = 600L * 1024 * 1024 // 600 MB exceeds 512 MB
        )

        val violations = snapshot.checkLimits(policy)
        assertTrue("Should detect memory limit exceeded", violations.any { it.type == ResourcePolicy.ViolationType.MEMORY_CRITICAL })
    }

    @Test
    fun `ServiceResourceSnapshot checkLimits detects storage limit exceeded`() {
        val policy = ResourcePolicy(
            maxStorageBytes = 2L * 1024 * 1024 * 1024 // 2 GB
        )

        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            storageBytes = 3L * 1024 * 1024 * 1024 // 3 GB exceeds 2 GB
        )

        val violations = snapshot.checkLimits(policy)
        assertTrue("Should detect storage limit exceeded", violations.any { it.type == ResourcePolicy.ViolationType.STORAGE_CRITICAL })
    }

    @Test
    fun `ResourceViolation toJson works`() {
        val violation = ResourceViolation(
            serviceId = "test-service",
            type = ResourcePolicy.ViolationType.CPU_WARNING,
            currentValue = 85.0,
            threshold = 80.0,
            timestamp = 1234567890,
            count = 2
        )

        val json = violation.toJson()
        assertEquals("test-service", json.getString("serviceId"))
        assertEquals("CPU_WARNING", json.getString("type"))
        assertEquals(85.0, json.getDouble("currentValue"), 0.01)
        assertEquals(80.0, json.getDouble("threshold"), 0.01)
        assertEquals(1234567890L, json.getLong("timestamp"))
        assertEquals(2, json.getInt("count"))
    }

    @Test
    fun `ServiceResourceSnapshot toJson works`() {
        val snapshot = ServiceResourceSnapshot(
            serviceId = "test",
            cpuPercent = 50.0,
            cpuMillis = 25000,
            memoryBytes = 256 * 1024 * 1024,
            storageBytes = 512 * 1024 * 1024,
            networkRxBytes = 1024 * 1024,
            networkTxBytes = 512 * 1024,
            openFiles = 42,
            temperatureCelsius = 35.5
        )

        val json = snapshot.toJson()
        assertEquals("test", json.getString("serviceId"))
        assertEquals(50.0, json.getDouble("cpuPercent"), 0.01)
        assertEquals(25000L, json.getLong("cpuMillis"))
        assertEquals(256L * 1024 * 1024, json.getLong("memoryBytes"))
        assertEquals(512L * 1024 * 1024, json.getLong("storageBytes"))
        assertEquals(35.5, json.getDouble("temperatureCelsius"), 0.01)
    }
}

/**
 * Tests for ResourceMonitor (mock-based since it needs Android Context).
 */
class ResourceMonitorTest {

    @Test
    fun `ResourcePolicy ViolationType enum has all values`() {
        val values = ResourcePolicy.ViolationType.values()
        assertEquals(10, values.size)

        val expected = setOf(
            "CPU_WARNING", "CPU_CRITICAL",
            "MEMORY_WARNING", "MEMORY_CRITICAL",
            "STORAGE_WARNING", "STORAGE_CRITICAL",
            "TEMP_WARNING", "TEMP_CRITICAL",
            "BATTERY_WARNING", "BATTERY_CRITICAL"
        )

        val actual = values.map { it.name }.toSet()
        assertEquals(expected, actual)
    }

    @Test
    fun `ResourcePolicy default constructors work`() {
        val system = ResourcePolicy.systemDefault()
        val user = ResourcePolicy.userDefault()
        val container = ResourcePolicy.containerDefault()

        assertNotNull(system)
        assertNotNull(user)
        assertNotNull(container)

        // Container should be stricter than user
        assertTrue(container.maxCpuMillis < user.maxCpuMillis)
        assertTrue(container.maxMemoryBytes < user.maxMemoryBytes)
        assertTrue(container.maxStorageBytes < user.maxStorageBytes)
    }
}