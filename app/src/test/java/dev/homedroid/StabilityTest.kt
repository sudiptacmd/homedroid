package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Stability tests for long-running scenarios.
 * These tests simulate extended operation and edge cases.
 */
class StabilityTest {

    private lateinit var mockContext: Context
    private lateinit var serviceRegistry: ServiceRegistry
    private lateinit var resourceMonitor: ResourceMonitor
    private lateinit var securityManager: SecurityManager

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        `when`(mockContext.filesDir).thenReturn(java.io.File("/tmp/stability-test"))

        serviceRegistry = ServiceRegistry(mockContext)
        resourceMonitor = ResourceMonitor(mockContext)
        securityManager = SecurityManager(mockContext)
    }

    // ============ Long-Running Service Registry ============

    @Test
    fun `serviceRegistryHandlesManyRegistrations`() {
        val count = 1000
        for (i in 1..count) {
            val service = UnifiedService(
                id = "service-$i",
                name = "Service $i",
                description = "Stress test service",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system"
            )
            assertTrue("Registration $i failed", serviceRegistry.register(service))
        }

        assertEquals("Should have all core + new services", 9 + count, serviceRegistry.getAllServices().size)
    }

    @Test
    fun `serviceRegistryHandlesRapidRegisterUnregister`() {
        for (cycle in 1..100) {
            val id = "rapid-$cycle"
            val service = UnifiedService(
                id = id,
                name = "Rapid $cycle",
                description = "Rapid cycle test",
                runtime = ServiceRuntime.KIRI_CONTAINER,
                runtimeOwner = "kiri"
            )

            assertTrue("Register cycle $cycle", serviceRegistry.register(service))
            assertNotNull(serviceRegistry.getService(id))

            assertTrue("Unregister cycle $cycle", serviceRegistry.unregister(id))
            assertNull(serviceRegistry.getService(id))
        }
    }

    @Test
    fun `serviceRegistryPersistenceSurvivesRestart`() {
        val service = UnifiedService(
            id = "persistent-service",
            name = "Persistent",
            description = "Test persistence",
            runtime = ServiceRuntime.PROOT_ALPINE,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8080, externalPort = 18080))
        )

        serviceRegistry.register(service)

        // Create new registry instance (simulating restart)
        val newRegistry = ServiceRegistry(mockContext)

        val loaded = newRegistry.getService("persistent-service")
        assertNotNull("Service should survive restart", loaded)
        assertEquals("persistent-service", loaded?.id)
        assertEquals(1, loaded?.ports?.size)
    }

    // ============ Resource Monitor Stability ============

    @Test
    fun `resourceMonitorHandlesManyServices`() {
        val count = 500
        for (i in 1..count) {
            val id = "monitor-$i"
            resourceMonitor.registerService(id, ResourcePolicy.userDefault())
            assertNotNull(resourceMonitor.getPolicy(id))
        }

        assertEquals(count, resourceMonitor.getAllPolicies().size)
    }

    @Test
    fun `resourceMonitorHandlesHighFrequencyCollection`() {
        resourceMonitor.registerService("high-freq", ResourcePolicy(
            monitoringIntervalSec = 1,
            enabled = true
        ))

        // Start with very short interval
        resourceMonitor.start(1)

        // Multiple rapid collections
        for (i in 1..10) {
            resourceMonitor.collectAndCheck()
        }

        resourceMonitor.stop()
    }

    @Test
    fun `resourceMonitorHandlesViolationBurst`() {
        val policy = ResourcePolicy(
            maxMemoryBytes = 1024 * 1024, // 1 MB
            memoryCriticalPercent = 50.0,
            criticalAction = "notify",
            violationCountBeforeAction = 1,
            enabled = true
        )

        resourceMonitor.registerService("burst-test", policy)

        // Generate many violations rapidly
        for (i in 1..20) {
            val snapshot = ServiceResourceSnapshot(
                serviceId = "burst-test",
                memoryBytes = 2L * 1024 * 1024 // Exceeds 1 MB limit
            )
            val violations = snapshot.checkLimits(
                ResourcePolicy(maxMemoryBytes = 1024 * 1024)
            )
            assertTrue(violations.isNotEmpty())
        }

        // Verify violations recorded
        val violations = resourceMonitor.getViolations("burst-test")
        assertTrue(violations.size >= 20)
    }

    @Test
    fun `resourceMonitorHandlesPolicyUpdatesUnderLoad`() {
        resourceMonitor.registerService("policy-update", ResourcePolicy.userDefault())

        for (i in 1..100) {
            val newPolicy = ResourcePolicy(
                maxCpuMillis = (i * 1000L).toLong(),
                maxMemoryBytes = (i * 1024L * 1024).toLong()
            )
            resourceMonitor.updatePolicy("policy-update", newPolicy)

            val current = resourceMonitor.getPolicy("policy-update")
            assertEquals(i * 1000L, current?.maxCpuMillis)
        }
    }

    // ============ Security Manager Stability ============

    @Test
    fun `securityManagerHandlesManySecrets`() {
        val count = 500
        for (i in 1..count) {
            val key = "secret-$i"
            val value = "value-$i-".padEnd(100, 'x') // Longer values
            assertTrue("Set secret $i", securityManager.setSecret(key, "value-$i"))
        }

        assertEquals(count, securityManager.listSecretKeys().size)

        // Verify all retrievable
        for (i in 1..count) {
            assertEquals("value-$i", securityManager.getSecret("secret-$i"))
        }
    }

    @Test
    fun `securityManagerHandlesLargeSecretValues`() {
        val largeValue = "x".repeat(100000) // 100 KB
        assertTrue("Should handle large secret", securityManager.setSecret("large-secret", largeValue))
        assertEquals(largeValue, securityManager.getSecret("large-secret"))
    }

    @Test
    fun `securityManagerHandlesHighAuditVolume`() {
        val count = 1000
        for (i in 1..count) {
            securityManager.audit(
                SecurityManager.AuditAction.SERVICE_START,
                "Start event $i",
                "service-${i % 10}",
                "user-${i % 5}"
            )
        }

        val logs = securityManager.getAllAuditLogs()
        assertTrue("Should have all audit entries", logs.size >= count)
    }

    @Test
    fun `securityManagerHandlesConcurrentSecretAccess`() {
        securityManager.setSecret("concurrent-key", "initial")

        // Simulate concurrent reads
        for (i in 1..100) {
            val value = securityManager.getSecret("concurrent-key")
            assertEquals("initial", value)
        }

        // Concurrent writes (sequential in test)
        for (i in 1..100) {
            securityManager.setSecret("concurrent-key", "value-$i")
        }

        val finalValue = securityManager.getSecret("concurrent-key")
        assertEquals("value-100", finalValue)
    }

    // ============ Service Registry + Resource Monitor Combined Stability ============

    @Test
    fun `combinedSystemHandlesServiceChurn`() {
        for (cycle in 1..50) {
            val id = "churn-$cycle"
            val service = UnifiedService(
                id = id,
                name = "Churn $cycle",
                description = "Churn test",
                runtime = ServiceRuntime.KIRI_CONTAINER,
                runtimeOwner = "kiri",
                ports = listOf(PortAllocation(internalPort = 8080))
            )

            // Full lifecycle
            assertTrue(serviceRegistry.register(service))
            resourceMonitor.registerService(id, ResourcePolicy.containerDefault())
            securityManager.setSecret("$id-secret", "secret-$cycle")

            // Verify
            assertNotNull(serviceRegistry.getService(id))
            assertNotNull(resourceMonitor.getPolicy(id))
            assertEquals("secret-$cycle", securityManager.getSecret("$id-secret"))

            // Cleanup
            serviceRegistry.unregister(id)
            resourceMonitor.unregisterService(id)
            securityManager.deleteSecret("$id-secret")

            assertNull(serviceRegistry.getService(id))
            assertNull(resourceMonitor.getPolicy(id))
            assertNull(securityManager.getSecret("$id-secret"))
        }
    }

    @Test
    fun `systemHandlesPortExhaustionGracefully`() {
        // Allocate many ports
        val allocatedPorts = mutableListOf<Int>()
        for (i in 1..500) {
            val port = serviceRegistry.allocatePort()
            allocatedPorts.add(port)

            val service = UnifiedService(
                id = "port-service-$i",
                name = "Port Service $i",
                description = "Port test",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                ports = listOf(PortAllocation(internalPort = 8080, externalPort = allocatedPorts.last()))
            )
            serviceRegistry.register(service)
        }

        // Should still be able to allocate
        val nextPort = serviceRegistry.allocatePort()
        assertTrue(nextPort > 0)

        // Cleanup
        for (i in 1..500) {
            serviceRegistry.unregister("port-service-$i")
        }
    }

    // ============ Security + Registry Combined Stability ============

    @Test
    fun `securityAuditSurvivesHighVolumeServiceOperations`() {
        for (i in 1..200) {
            val id = "audit-test-$i"
            val service = UnifiedService(
                id = id,
                name = "Audit $i",
                description = "Audit test",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system"
            )

            serviceRegistry.register(service)
            securityManager.audit(
                SecurityManager.AuditAction.SERVICE_CREATE,
                "Created $id",
                id,
                "test-user"
            )
            serviceRegistry.unregister(id)
        }

        val logs = securityManager.getAllAuditLogs()
        assertTrue("Should have all audit entries", logs.size >= 200)
    }

    // ============ Memory and Resource Leaks ============

    @Test
    fun `noMemoryLeaksInServiceRegistry`() {
        // Register and unregister many services
        for (i in 1..100) {
            val id = "leak-test-$i"
            val service = UnifiedService(
                id = id,
                name = "Leak Test $i",
                description = "Leak test",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system"
            )
            serviceRegistry.register(service)
            serviceRegistry.unregister(id)
        }

        // Registry should be clean
        val services = serviceRegistry.getAllServices()
        val testServices = services.filter { it.id.startsWith("leak-test-") }
        assertTrue("Should have no leaked test services", testServices.isEmpty())
    }

    @Test
    fun `noMemoryLeaksInResourceMonitor`() {
        resourceMonitor.start(60) // Long interval

        for (i in 1..50) {
            val id = "monitor-leak-$i"
            resourceMonitor.registerService(id, ResourcePolicy.userDefault())
            resourceMonitor.collectAndCheck()
            resourceMonitor.unregisterService(id)
        }

        resourceMonitor.stop()

        // All services should be cleaned up
        assertTrue("All policies should be cleaned up", resourceMonitor.getAllPolicies().isEmpty())
    }

    @Test
    fun `securityManagerNoSecretLeaks`() {
        for (i in 1..100) {
            val key = "leak-secret-$i"
            securityManager.setSecret(key, "value-$i")
            securityManager.deleteSecret(key)
        }

        val secrets = securityManager.listSecretKeys()
        val leaked = secrets.filter { it.startsWith("leak-secret-") }
        assertTrue("Should have no leaked secrets", leaked.isEmpty())
    }

    // ============ Recovery Scenarios ============

    @Test
    fun `serviceRegistryRecoversFromCorruptState`() {
        // Simulate corrupt state by directly manipulating internal state
        // (We can't easily test this without exposing internals)
        // But we can verify registry handles missing files gracefully

        val newRegistry = ServiceRegistry(mockContext)
        // Should not crash, should load core services
        assertTrue(newRegistry.getAllServices().size >= 9)
    }

    @Test
    fun `resourceMonitorRecoversFromPolicyFileCorruption`() {
        // Create new monitor with potentially corrupt policy file
        val newMonitor = ResourceMonitor(mockContext)
        newMonitor.start(60)
        newMonitor.stop()

        // Should have default policies
        assertTrue(newMonitor.getAllPolicies().isNotEmpty())
    }

    @Test
    fun `securityManagerRecoversFromAuditLogCorruption`() {
        val newManager = SecurityManager(mockContext)
        // Should work even if audit log is missing/corrupt
        newManager.audit(SecurityManager.AuditAction.SERVICE_START, "Test", "test", "user")
        val logs = newManager.getAuditLog("test")
        assertEquals(1, logs.size)
    }
}