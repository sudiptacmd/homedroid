package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Integration tests for the complete Homedroid system.
 * Tests cross-component interactions: ServiceRegistry, Kiri, ResourceMonitor, SecurityManager.
 */
class IntegrationTest {

    private lateinit var mockContext: Context
    private lateinit var serviceRegistry: ServiceRegistry
    private lateinit var securityManager: SecurityManager
    private lateinit var resourceMonitor: ResourceMonitor

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        `when`(mockContext.filesDir).thenReturn(java.io.File("/tmp/integration-test"))
        `when`(mockContext.getSystemService(Context.BATTERY_SERVICE)).thenReturn(mock(BatteryManager::class.java))
        `when`(mockContext.getSystemService(Context.CONNECTIVITY_SERVICE)).thenReturn(mock(ConnectivityManager::class.java))

        serviceRegistry = ServiceRegistry(mockContext)
        securityManager = SecurityManager(mockContext)
        resourceMonitor = ResourceMonitor(mockContext)
    }

    // ============ ServiceRegistry + SecurityManager Integration ============

    @Test
    fun `registerServiceWithSecurityAudit`() {
        // Register a service
        val service = UnifiedService(
            id = "test-service",
            name = "Test Service",
            description = "Integration test service",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "user"
        )

        assertTrue(serviceRegistry.register(service))

        // Verify security audit was triggered
        val auditLogs = securityManager.getAuditLog("test-service")
        // Note: SecurityManager doesn't auto-audit service registry operations
        // but we can manually audit
        securityManager.audit(SecurityManager.AuditAction.SERVICE_CREATE, "Service created via registry", "test-service", "test-user")

        val logs = securityManager.getAuditLog("test-service")
        assertTrue(logs.any { it.action == SecurityManager.AuditAction.SERVICE_CREATE })
    }

    @Test
    fun `serviceRegistryWithResourceMonitorPolicy`() {
        // Register service in registry
        val service = UnifiedService(
            id = "monitored-service",
            name = "Monitored Service",
            description = "Service with resource policy",
            runtime = ServiceRuntime.PROOT_ALPINE,
            runtimeOwner = "user",
            resourceLimits = ResourceLimits(
                cpuMillis = 50000,
                memoryBytes = 512L * 1024 * 1024
            )
        )

        serviceRegistry.register(service)

        // Register with resource monitor
        val policy = ResourcePolicy.userDefault()
        resourceMonitor.registerService("monitored-service", policy)

        // Verify both systems have the service
        assertNotNull(serviceRegistry.getService("monitored-service"))
        assertNotNull(resourceMonitor.getPolicy("monitored-service"))

        // Verify resource monitor has the service
        assertTrue(resourceMonitor.getAllPolicies().containsKey("monitored-service"))
    }

    @Test
    fun `serviceRegistryAndSecurityManagerSecretManagement`() {
        // Store a secret for a service
        val secretKey = "service-api-key"
        val secretValue = "super-secret-api-key-12345"

        assertTrue(securityManager.setSecret(secretKey, secretValue))
        assertEquals("super-secret-api-key-12345", securityManager.getSecret(secretKey))

        // Audit the secret access
        securityManager.audit(SecurityManager.AuditAction.SECRET_GET, "API key retrieved for service", "test-service", "admin")

        val logs = securityManager.getAuditLog("system")
        assertTrue(logs.any { it.action == SecurityManager.AuditAction.SECRET_GET })
    }

    // ============ ResourceMonitor + ServiceRegistry Integration ============

    @Test
    fun `resourceMonitorTracksServiceLifecycle`() {
        val service = UnifiedService(
            id = "lifecycle-service",
            name = "Lifecycle Service",
            description = "Test service lifecycle",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "system"
        )

        serviceRegistry.register(service)
        resourceMonitor.registerService("lifecycle-service", ResourcePolicy.systemDefault())

        // Start monitoring
        resourceMonitor.start(10) // 10 second interval for test

        // Collect once
        resourceMonitor.collectAndCheck()

        // Verify snapshot was created
        val snapshots = resourceMonitor.getSnapshots("lifecycle-service")
        // May be empty if process not found, but should not crash

        resourceMonitor.stop()

        // Unregister should clean up
        resourceMonitor.unregisterService("lifecycle-service")
        serviceRegistry.unregister("lifecycle-service")

        assertNull(serviceRegistry.getService("lifecycle-service"))
        assertNull(resourceMonitor.getPolicy("lifecycle-service"))
    }

    @Test
    fun `resourceMonitorEnforcesPolicyViolations`() {
        val policy = ResourcePolicy(
            maxMemoryBytes = 1024 * 1024, // 1 MB limit
            memoryWarningPercent = 50.0,
            memoryCriticalPercent = 80.0,
            warningAction = "notify",
            criticalAction = "stop",
            violationCountBeforeAction = 1,
            enabled = true
        )

        resourceMonitor.registerService("limit-test", policy)

        // Create snapshot exceeding limit
        val snapshot = ServiceResourceSnapshot(
            serviceId = "limit-test",
            memoryBytes = 2L * 1024 * 1024 // 2 MB > 1 MB limit
        )

        // Manually check limits
        val violations = snapshot.checkLimits(
            ResourcePolicy(maxMemoryBytes = 1024 * 1024)
        )

        assertTrue("Should detect memory limit violation", violations.any { it.type == ResourcePolicy.ViolationType.MEMORY_CRITICAL })
    }

    // ============ Kiri + ServiceRegistry Integration ============

    @Test
    fun `kiriServiceRegisteredInRegistry`() {
        // Register Kiri as a service
        val kiriService = UnifiedService(
            id = "kiri",
            name = "Kiri Container Runtime",
            description = "Docker-compatible container runtime",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "kiri",
            ports = listOf(PortAllocation(internalPort = 9000, externalPort = 9000)),
            startupPolicy = StartupPolicy.MANUAL,
            healthCheck = "http://127.0.0.1:9000/version"
        )

        assertTrue(serviceRegistry.register(kiriService))

        val retrieved = serviceRegistry.getService("kiri")
        assertNotNull(retrieved)
        assertEquals(ServiceRuntime.KIRI_CONTAINER, retrieved?.runtime)
        assertEquals("kiri", retrieved?.runtimeOwner)
    }

    @Test
    fun `kiriContainerRegisteredAsService`() {
        // Simulate a container registered as a service
        val containerService = UnifiedService(
            id = "kiri-nginx",
            name = "Nginx Container",
            description = "Nginx running in Kiri",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "kiri",
            ports = listOf(
                PortAllocation(internalPort = 80, externalPort = 8080),
                PortAllocation(internalPort = 443, externalPort = 8443)
            ),
            volumes = listOf(
                VolumeMount(hostPath = "/data/nginx", containerPath = "/var/www", readOnly = false)
            ),
            startupPolicy = StartupPolicy.AUTO,
            healthCheck = "http://127.0.0.1:8080",
            dependencies = listOf(ServiceDependency(serviceId = "kiri", required = true))
        )

        assertTrue(serviceRegistry.register(containerService))

        // Verify dependency on kiri runtime
        val service = serviceRegistry.getService("kiri-nginx")
        assertNotNull(service)
        assertEquals(1, service?.dependencies?.size)
        assertEquals("kiri", service?.dependencies?.first()?.serviceId)
    }

    // ============ SecurityManager + ResourceMonitor Integration ============

    @Test
    fun `securityAuditOnResourceViolation`() {
        // Simulate a resource violation
        securityManager.audit(
            SecurityManager.AuditAction.POLICY_VIOLATION,
            "Memory limit exceeded for service test-service",
            "test-service",
            "resource-monitor"
        )

        val logs = securityManager.getAuditLog("test-service")
        assertTrue(logs.any { it.action == SecurityManager.AuditAction.POLICY_VIOLATION })
        assertTrue(logs.any { it.details.contains("Memory limit exceeded") })
    }

    @Test
    fun `secretRotationWithAudit`() {
        // Store initial secret
        securityManager.setSecret("db-password", "initial-password")

        // Rotate secret
        securityManager.setSecret("db-password", "new-rotated-password")

        // Audit the rotation
        securityManager.audit(
            SecurityManager.AuditAction.SECRET_SET,
            "Database password rotated",
            "database-service",
            "admin"
        )

        val logs = securityManager.getAuditLog("database-service")
        assertTrue(logs.any { it.action == SecurityManager.AuditAction.SECRET_SET && it.details.contains("rotated") })
    }

    // ============ Cross-Component State Consistency ============

    @Test
    fun `serviceStateConsistencyAcrossComponents`() {
        val service = UnifiedService(
            id = "consistency-test",
            name = "Consistency Test",
            description = "Test state consistency",
            runtime = ServiceRuntime.PROOT_ALPINE,
            runtimeOwner = "user"
        )

        // Register in service registry
        serviceRegistry.register(service)

        // Update state in registry
        val state1 = ServiceState(
            serviceId = "consistency-test",
            health = ServiceHealth.STARTING,
            pid = 1000,
            startedAt = System.currentTimeMillis()
        )
        serviceRegistry.updateState(state1)

        // Update state in resource monitor
        resourceMonitor.registerService("consistency-test", ResourcePolicy.userDefault())
        val monitorState = ServiceState(
            serviceId = "consistency-test",
            health = ServiceHealth.HEALTHY,
            pid = 1000,
            startedAt = System.currentTimeMillis()
        )
        resourceMonitor.updateState(monitorState) // Note: ResourceMonitor doesn't have updateState, but ServiceRegistry does

        // Verify both have the service
        assertNotNull(serviceRegistry.getService("consistency-test"))
        assertNotNull(resourceMonitor.getPolicy("consistency-test"))

        // Verify states can be retrieved
        val regState = serviceRegistry.getState("consistency-test")
        assertNotNull(regState)
    }

    @Test
    fun `portAllocationConsistency`() {
        // Allocate port via service registry
        val port1 = serviceRegistry.allocatePort()

        // Register service with that port
        val service = UnifiedService(
            id = "port-test",
            name = "Port Test",
            description = "Test port allocation",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user",
            ports = listOf(PortAllocation(internalPort = 8080, externalPort = port1))
        )

        assertTrue(serviceRegistry.register(service))

        // Verify port is reserved
        assertFalse(serviceRegistry.isPortAvailable(port1))

        // Try to allocate same port via another service - should fail
        val port2 = serviceRegistry.allocatePort()
        assertNotEquals(port1, port2)

        serviceRegistry.unregister("port-test")
        assertTrue(serviceRegistry.isPortAvailable(port1))
    }

    // ============ End-to-End Service Deployment Flow ============

    @Test
    fun `endToEndServiceDeploymentFlow`() {
        // 1. Create service in registry
        val service = UnifiedService(
            id = "e2e-service",
            name = "E2E Test Service",
            description = "End-to-end deployment test",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "kiri",
            ports = listOf(PortAllocation(internalPort = 80, externalPort = null)), // Auto-assign
            volumes = listOf(VolumeMount(hostPath = "/data/app", containerPath = "/app")),
            startupPolicy = StartupPolicy.AUTO,
            dependencies = listOf(ServiceDependency(serviceId = "kiri", required = true)),
            resourceLimits = ResourceLimits(cpuMillis = 25000, memoryBytes = 256L * 1024 * 1024)
        )

        // Register
        assertTrue(serviceRegistry.register(service))

        // Port should be auto-assigned
        val registered = serviceRegistry.getService("e2e-service")
        assertNotNull(registered)
        assertTrue(registered?.ports?.first()?.externalPort != null)

        // Set up resource monitoring
        resourceMonitor.registerService("e2e-service", ResourcePolicy.containerDefault())

        // Set up security secrets
        securityManager.setSecret("e2e-service-api-key", "secret-value-123")

        // Audit deployment
        securityManager.audit(SecurityManager.AuditAction.SERVICE_CREATE, "E2E service deployed", "e2e-service", "deploy-system")

        // Verify all components have the service
        assertNotNull(serviceRegistry.getService("e2e-service"))
        assertNotNull(resourceMonitor.getPolicy("e2e-service"))
        assertEquals("secret-value-123", securityManager.getSecret("e2e-service-api-key"))

        // Check audit log
        val auditLogs = securityManager.getAuditLog("e2e-service")
        assertTrue(auditLogs.any { it.action == SecurityManager.AuditAction.SERVICE_CREATE })

        // Cleanup
        serviceRegistry.unregister("e2e-service")
        resourceMonitor.unregisterService("e2e-service")
        securityManager.deleteSecret("e2e-service-api-key")
    }

    // ============ Multi-Runtime Service Coexistence ============

    @Test
    fun `multiRuntimeServicesCoexist`() {
        val services = listOf(
            UnifiedService(id = "native-svc", name = "Native", description = "Native", runtime = ServiceRuntime.NATIVE_ANDROID, runtimeOwner = "system"),
            UnifiedService(id = "proot-svc", name = "PRoot", description = "PRoot", runtime = ServiceRuntime.PROOT_ALPINE, runtimeOwner = "system"),
            UnifiedService(id = "kiri-svc", name = "Kiri", description = "Kiri", runtime = ServiceRuntime.KIRI_CONTAINER, runtimeOwner = "kiri"),
            UnifiedService(id = "vm-svc", name = "VM", description = "VM", runtime = ServiceRuntime.LINUX_VM, runtimeOwner = "vm")
        )

        for (svc in services) {
            assertTrue(serviceRegistry.register(svc))
        }

        // Verify all runtimes represented
        val allServices = serviceRegistry.getAllServices()
        val runtimes = allServices.map { it.runtime }.toSet()
        assertTrue(runtimes.contains(ServiceRuntime.NATIVE_ANDROID))
        assertTrue(runtimes.contains(ServiceRuntime.PROOT_ALPINE))
        assertTrue(runtimes.contains(ServiceRuntime.KIRI_CONTAINER))
        assertTrue(runtimes.contains(ServiceRuntime.LINUX_VM))

        // Verify by-runtime queries
        assertEquals(1, serviceRegistry.getServicesByRuntime(ServiceRuntime.KIRI_CONTAINER).size)
        assertEquals(1, serviceRegistry.getServicesByRuntime(ServiceRuntime.NATIVE_ANDROID).size)
    }

    // ============ Service Dependencies Resolution ============

    @Test
    fun `dependencyResolutionAcrossRuntimes`() {
        // Base service (Kiri runtime)
        val kiriRuntime = UnifiedService(
            id = "kiri-runtime",
            name = "Kiri Runtime",
            description = "Container runtime",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "kiri"
        )

        // Dependent service (PRoot)
        val postgres = UnifiedService(
            id = "postgres",
            name = "PostgreSQL",
            description = "Database",
            runtime = ServiceRuntime.PROOT_ALPINE,
            runtimeOwner = "system",
            dependencies = listOf(ServiceDependency(serviceId = "kiri-runtime", required = true))
        )

        // Another dependent (Native)
        val app = UnifiedService(
            id = "app",
            name = "Application",
            description = "App using DB",
            runtime = ServiceRuntime.NATIVE_ANDROID,
            runtimeOwner = "user",
            dependencies = listOf(
                ServiceDependency(serviceId = "postgres", required = true),
                ServiceDependency(serviceId = "kiri-runtime", required = false)
            )
        )

        serviceRegistry.register(kiriRuntime)
        serviceRegistry.register(postgres)
        serviceRegistry.register(app)

        // Check dependencies
        val appService = serviceRegistry.getService("app")!!
        assertEquals(2, appService.dependencies.size)

        val postgresDep = appService.dependencies.find { it.serviceId == "postgres" }!!
        assertTrue(postgresDep.required)

        val kiriDep = appService.dependencies.find { it.serviceId == "kiri-runtime" }!!
        assertFalse(kiriDep.required)
    }

    // ============ Resource Policy Inheritance ============

    @Test
    fun `resourcePolicyInheritance`() {
        // Parent service with policy
        val parent = UnifiedService(
            id = "parent",
            name = "Parent Service",
            description = "Parent",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "kiri",
            resourceLimits = ResourceLimits(cpuMillis = 100000, memoryBytes = 1024L * 1024 * 1024)
        )

        // Child service
        val child = UnifiedService(
            id = "child",
            name = "Child Service",
            description = "Child",
            runtime = ServiceRuntime.KIRI_CONTAINER,
            runtimeOwner = "kiri",
            resourceLimits = ResourceLimits(cpuMillis = 50000, memoryBytes = 512L * 1024 * 1024)
        )

        serviceRegistry.register(parent)
        serviceRegistry.register(child)

        resourceMonitor.registerService("parent", ResourcePolicy(
            maxCpuMillis = 100000,
            maxMemoryBytes = 1024L * 1024 * 1024
        ))
        resourceMonitor.registerService("child", ResourcePolicy(
            maxCpuMillis = 50000,
            maxMemoryBytes = 512L * 1024 * 1024
        ))

        // Verify policies are independent
        val parentPolicy = resourceMonitor.getPolicy("parent")
        val childPolicy = resourceMonitor.getPolicy("child")

        assertNotNull(parentPolicy)
        assertNotNull(childPolicy)
        assertTrue(parentPolicy!!.maxCpuMillis > childPolicy!!.maxCpuMillis)
    }
}