package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Unit tests for ServiceRegistry and UnifiedService.
 */
class ServiceRegistryTest {

    private lateinit var registry: ServiceRegistry
    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        `when`(mockContext.filesDir).thenReturn(java.io.File("/tmp/test-registry"))
        registry = ServiceRegistry(mockContext)
    }

    @Test
    fun `registerCoreServices creates expected services`() {
        val services = registry.getAllServices()
        val coreServices = services.filter { it.isCore }

        assertTrue("Should have core services", coreServices.size >= 9)

        val ids = coreServices.map { it.id }.toSet()
        assertTrue("Should have ssh", ids.contains("ssh"))
        assertTrue("Should have web", ids.contains("web"))
        assertTrue("Should have tunnel", ids.contains("tunnel"))
        assertTrue("Should have tailscale", ids.contains("tailscale"))
        assertTrue("Should have camera", ids.contains("camera"))
        assertTrue("Should have ai", ids.contains("ai"))
        assertTrue("Should have wol", ids.contains("wol"))
        assertTrue("Should have solver", ids.contains("solver"))
        assertTrue("Should have repeater", ids.contains("repeater"))
        assertTrue("Should have network", ids.contains("network"))
    }

    @Test
    fun `getServicesByRuntime filters correctly`() {
        val nativeServices = registry.getServicesByRuntime(ServiceRuntime.NATIVE_ANDROID)
        assertTrue("Should have native services", nativeServices.size >= 9)

        for (s in nativeServices) {
            assertEquals("All should be NATIVE_ANDROID", ServiceRuntime.NATIVE_ANDROID, s.runtime)
        }

        val prootServices = registry.getServicesByRuntime(ServiceRuntime.PROOT_ALPINE)
        // Core services don't include PRoot ones, those are registered via Apps
        assertEquals("Core shouldn't have PRoot", 0, prootServices.size)
    }

    @Test
    fun `getServicesByOwner filters correctly`() {
        val systemServices = registry.getServicesByOwner("system")
        assertTrue("Should have system services", systemServices.size >= 9)

        for (s in systemServices) {
            assertEquals("All should be system-owned", "system", s.runtimeOwner)
        }
    }

    @Test
    fun `registerCustomService succeeds`() {
        val service = UnifiedService(
            id = "test-service",
            name = "Test Service",
            description = "A test service",
            runtime = ServiceRuntime.PROOT_ALPINE,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8080))
        )

        assertTrue("Registration should succeed", registry.register(service))

        val retrieved = registry.getService("test-service")
        assertNotNull("Service should be retrievable", retrieved)
        assertEquals("test-service", retrieved?.id)
        assertEquals("Test Service", retrieved?.name)
        assertEquals(ServiceRuntime.PROOT_ALPINE, retrieved?.runtime)
    }

    @Test
    fun `registerDuplicateService fails`() {
        val service = UnifiedService(
            id = "duplicate-test",
            name = "Duplicate Test",
            description = "Test",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "user"
        )

        assertTrue("First registration should succeed", registry.register(service))
        assertFalse("Second registration should fail", registry.register(service))
    }

    @Test
    fun `unregisterService works`() {
        val service = UnifiedService(
            id = "to-unregister",
            name = "To Unregister",
            description = "Test",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user"
        )

        registry.register(service)
        assertTrue("Should exist before unregister", registry.getService("to-unregister") != null)

        assertTrue("Unregister should succeed", registry.unregister("to-unregister"))
        assertNull("Should not exist after unregister", registry.getService("to-unregister"))
    }

    @Test
    fun `portAllocation works`() {
        val port = registry.allocatePort()
        assertTrue("Port should be in range", port in ServiceRegistry.PORT_RANGE_START..ServiceRegistry.PORT_RANGE_END)

        val service = UnifiedService(
            id = "port-test",
            name = "Port Test",
            description = "Test",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8080, externalPort = port))
        )

        registry.register(service)
        assertFalse("Port should be reserved", registry.isPortAvailable(port))

        registry.unregister("port-test")
        assertTrue("Port should be released", registry.isPortAvailable(port))
    }

    @Test
    fun `reservedPortsAreNotAvailable`() {
        for (port in ServiceRegistry.RESERVED_PORTS) {
            assertFalse("Port $port should be reserved", registry.isPortAvailable(port))
        }
    }

    @Test
    fun `portConflictDetection works`() {
        val port = registry.allocatePort()

        val service1 = UnifiedService(
            id = "service1",
            name = "Service 1",
            description = "Test",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8080, externalPort = port))
        )
        registry.register(service1)

        val service2 = UnifiedService(
            id = "service2",
            name = "Service 2",
            description = "Test",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8081, externalPort = port))
        )

        val conflicts = registry.getPortConflicts(service2)
        assertTrue("Should detect conflict on port $port", conflicts.contains(port))
    }

    @Test
    fun `dependencyValidation works`() {
        // Self-dependency should fail
        val selfDepService = UnifiedService(
            id = "self-dep",
            name = "Self Dependency",
            description = "Test",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user",
            dependencies = listOf(ServiceDependency(serviceId = "self-dep"))
        )

        assertFalse("Self-dependency should be rejected", try { registry.register(selfDepService); false } catch (e: IllegalArgumentException) { true })
    }

    @Test
    fun `serviceStateManagement works`() {
        val service = UnifiedService(
            id = "state-test",
            name = "State Test",
            description = "Test",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user"
        )
        registry.register(service)

        val initialState = registry.getState("state-test")
        assertNotNull("Initial state should exist", initialState)
        assertEquals("Initial health should be UNKNOWN", ServiceHealth.UNKNOWN, initialState?.health)

        val newState = ServiceState(
            serviceId = "state-test",
            health = ServiceHealth.HEALTHY,
            pid = 1234,
            startedAt = System.currentTimeMillis(),
            restartCount = 0
        )

        assertTrue("State update should succeed", registry.updateState(newState))

        val updatedState = registry.getState("state-test")
        assertEquals("Health should be HEALTHY", ServiceHealth.HEALTHY, updatedState?.health)
        assertEquals("PID should be 1234", 1234, updatedState?.pid)
    }

    @Test
    fun `getAllServices returns all registered`() {
        val all = registry.getAllServices()
        assertTrue("Should have at least core services", all.size >= 9)
    }

    @Test
    fun `getAllStates returns all states`() {
        val allStates = registry.getAllStates()
        assertTrue("Should have states for all services", allStates.size >= 9)
    }
}

/**
 * Unit tests for UnifiedService data class and related classes.
 */
class UnifiedServiceTest {

    @Test
    fun `UnifiedService creation with all fields`() {
        val service = UnifiedService(
            id = "test",
            name = "Test Service",
            description = "Description",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "user",
            version = "1.0.0",
            runtimeVersion = "kiri-0.1.0",
            ports = listOf(
                PortAllocation(internalPort = 80, externalPort = 8080),
                PortAllocation(internalPort = 443, externalPort = 8443, protocol = "tcp")
            ),
            volumes = listOf(
                VolumeMount(hostPath = "/data/app", containerPath = "/app", readOnly = false)
            ),
            dataDir = "/data/app",
            configDir = "/config",
            startupPolicy = StartupPolicy.AUTO,
            dependencies = listOf(
                ServiceDependency(serviceId = "postgres", required = true)
            ),
            healthCheck = "http://localhost:8080/health",
            resourceLimits = ResourceLimits(
                cpuMillis = 50000,
                memoryBytes = 512 * 1024 * 1024,
                storageBytes = 2 * 1024 * 1024 * 1024
            ),
            labels = mapOf("team" to "backend"),
            annotations = mapOf("deployed-by" to "ci")
        )

        assertEquals("test", service.id)
        assertEquals("Test Service", service.name)
        assertEquals(ServiceRuntime.KIRI_CONTAINER, service.runtime)
        assertEquals("user", service.runtimeOwner)
        assertEquals("1.0.0", service.version)
        assertEquals("kiri-0.1.0", service.runtimeVersion)
        assertEquals(2, service.ports.size)
        assertEquals(1, service.volumes.size)
        assertEquals("/data/app", service.dataDir)
        assertEquals("/config", service.configDir)
        assertEquals(StartupPolicy.AUTO, service.startupPolicy)
        assertEquals(1, service.dependencies.size)
        assertEquals("http://localhost:8080/health", service.healthCheck)
        assertEquals(50000, service.resourceLimits.cpuMillis)
        assertEquals(512 * 1024 * 1024, service.resourceLimits.memoryBytes)
        assertEquals("backend", service.labels["team"])
        assertEquals("ci", service.annotations["deployed-by"])
        assertEquals("user/test", service.instanceKey)
        assertFalse(service.isCore)
    }

    @Test
    fun `UnifiedService copy works`() {
        val original = UnifiedService(
            id = "original",
            name = "Original",
            description = "Desc",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "system"
        )

        val copied = original.copy(
            id = "copy",
            name = "Copy",
            runtime = ServiceRuntime.KIRI_CONTAINER
        )

        assertEquals("copy", copied.id)
        assertEquals("Copy", copied.name)
        assertEquals(ServiceRuntime.KIRI_CONTAINER, copied.runtime)
        assertEquals("system", copied.runtimeOwner) // Unchanged
        assertEquals("original", original.id) // Original unchanged
    }

    @Test
    fun `UnifiedService toJson works`() {
        val service = UnifiedService(
            id = "json-test",
            name = "JSON Test",
            description = "Test",
            runtime = ServiceRuntime.PROOT_ALPINE,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8080, externalPort = 8080)),
            startupPolicy = StartupPolicy.AUTO
        )

        val json = service.toJson()
        assertEquals("json-test", json.getString("id"))
        assertEquals("JSON Test", json.getString("name"))
        assertEquals("PROOT_ALPINE", json.getString("runtime"))
        assertEquals("user", json.getString("runtimeOwner"))
        assertEquals("AUTO", json.getString("startupPolicy"))
        assertEquals(1, json.getJSONArray("ports").length())
    }

    @Test
    fun `PortAllocation toJson works`() {
        val port = PortAllocation(
            internalPort = 80,
            externalPort = 8080,
            protocol = "tcp",
            bindAddress = "127.0.0.1"
        )

        val json = port.toJson()
        assertEquals(80, json.getInt("internalPort"))
        assertEquals(8080, json.getInt("externalPort"))
        assertEquals("tcp", json.getString("protocol"))
        assertEquals("127.0.0.1", json.getString("bindAddress"))
    }

    @Test
    fun `VolumeMount toJson works`() {
        val vol = VolumeMount(
            hostPath = "/host/data",
            containerPath = "/app/data",
            readOnly = true,
            type = "volume"
        )

        val json = vol.toJson()
        assertEquals("/host/data", json.getString("hostPath"))
        assertEquals("/app/data", json.getString("containerPath"))
        assertTrue(json.getBoolean("readOnly"))
        assertEquals("volume", json.getString("type"))
    }

    @Test
    fun `ServiceDependency toJson works`() {
        val dep = ServiceDependency(
            serviceId = "postgres",
            required = true,
            condition = "healthy"
        )

        val json = dep.toJson()
        assertEquals("postgres", json.getString("serviceId"))
        assertTrue(json.getBoolean("required"))
        assertEquals("healthy", json.getString("condition"))
    }

    @Test
    fun `ResourceLimits toJson works`() {
        val limits = ResourceLimits(
            cpuMillis = 100000,
            memoryBytes = 1024 * 1024 * 1024,
            storageBytes = 10 * 1024 * 1024 * 1024,
            maxOpenFiles = 1024,
            networkBandwidthKbps = 10000
        )

        val json = limits.toJson()
        assertEquals(100000, json.getLong("cpuMillis"))
        assertEquals(1024L * 1024 * 1024, json.getLong("memoryBytes"))
        assertEquals(10L * 1024 * 1024 * 1024, json.getLong("storageBytes"))
        assertEquals(1024, json.getInt("maxOpenFiles"))
        assertEquals(10000, json.getLong("networkBandwidthKbps"))
    }

    @Test
    fun `ServiceRuntime extensions work`() {
        assertEquals("Native Android", ServiceRuntime.NATIVE_ANDROID.displayName())
        assertEquals("PRoot + Alpine", ServiceRuntime.PROOT_ALPINE.displayName())
        assertEquals("Kiri Container", ServiceRuntime.KIRI_CONTAINER.displayName())
        assertEquals("Linux VM", ServiceRuntime.LINUX_VM.displayName())

        assertFalse(ServiceRuntime.NATIVE_ANDROID.requiresRoot())
        assertFalse(ServiceRuntime.PROOT_ALPINE.requiresRoot())
        assertTrue(ServiceRuntime.KIRI_CONTAINER.requiresRoot())
        assertFalse(ServiceRuntime.LINUX_VM.requiresRoot())

        assertTrue(ServiceRuntime.NATIVE_ANDROID.isAvailableOnStandardAndroid())
        assertTrue(ServiceRuntime.PROOT_ALPINE.isAvailableOnStandardAndroid())
        assertFalse(ServiceRuntime.KIRI_CONTAINER.isAvailableOnStandardAndroid())
        assertFalse(ServiceRuntime.LINUX_VM.isAvailableOnStandardAndroid())
    }

    @Test
    fun `ServiceHealth displayName works`() {
        assertEquals("Healthy", ServiceHealth.HEALTHY.displayName())
        assertEquals("Degraded", ServiceHealth.DEGRADED.displayName())
        assertEquals("Unhealthy", ServiceHealth.UNHEALTHY.displayName())
        assertEquals("Unknown", ServiceHealth.UNKNOWN.displayName())
        assertEquals("Starting", ServiceHealth.STARTING.displayName())
        assertEquals("Stopping", ServiceHealth.STOPPING.displayName())
    }
}

/**
 * Tests for ServiceState and ResourceUsage.
 */
class ServiceStateTest {

    @Test
    fun `ServiceState toJson works`() {
        val state = ServiceState(
            serviceId = "test-service",
            health = ServiceHealth.HEALTHY,
            pid = 1234,
            startedAt = 1000000,
            stoppedAt = 0,
            restartCount = 2,
            lastError = null,
            resourceUsage = ResourceUsage(
                cpuPercent = 15.5,
                memoryBytes = 256 * 1024 * 1024,
                storageBytes = 512 * 1024 * 1024,
                networkRxBytes = 1024 * 1024,
                networkTxBytes = 512 * 1024,
                openFiles = 42
            ),
            allocatedPorts = listOf(
                PortAllocation(internalPort = 8080, externalPort = 8080)
            ),
            metadata = mapOf("version" to "1.0.0")
        )

        val json = state.toJson()
        assertEquals("test-service", json.getString("serviceId"))
        assertEquals("HEALTHY", json.getString("health"))
        assertEquals("Healthy", json.getString("healthDisplay"))
        assertEquals(1234, json.getInt("pid"))
        assertEquals(1000000, json.getLong("startedAt"))
        assertEquals(2, json.getInt("restartCount"))
        assertTrue(json.isNull("lastError"))
        assertEquals(1, json.getJSONArray("allocatedPorts").length())
    }

    @Test
    fun `ResourceUsage toJson works`() {
        val usage = ResourceUsage(
            cpuPercent = 45.2,
            memoryBytes = 512 * 1024 * 1024,
            storageBytes = 1024 * 1024 * 1024,
            networkRxBytes = 10 * 1024 * 1024,
            networkTxBytes = 5 * 1024 * 1024,
            openFiles = 100,
            timestamp = 1234567890
        )

        val json = usage.toJson()
        assertEquals(45.2, json.getDouble("cpuPercent"), 0.01)
        assertEquals(512 * 1024 * 1024, json.getLong("memoryBytes"))
        assertEquals(1024 * 1024 * 1024, json.getLong("storageBytes"))
    }
}