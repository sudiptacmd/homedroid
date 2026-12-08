package dev.homedroid

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * Central registry for all services across all runtimes.
 * Single source of truth for service definitions, state, port allocation, and dependencies.
 */
class ServiceRegistry(private val ctx: Context) {

    companion object {
        private const val TAG = "ServiceRegistry"
        private const val STATE_FILE = "service-registry.json"
        private const val PORT_RANGE_START = 10000
        private const val PORT_RANGE_END = 20000
        private const val RESERVED_PORTS: Set<Int> = setOf(
            8022, 8080, 8096, 8081, 6800, 9696, 8191, 7878, 8989, 5055,
            8123, 2283, 3000, 1053, 18830, 8825, 8384, 22000, 21027,
            8000, 5212, 25565, 8800, 8801, 8090, 8891
        )
    }

    // Thread-safe storage
    private val services = ConcurrentHashMap<String, UnifiedService>()
    private val states = ConcurrentHashMap<String, ServiceState>()
    private val portAllocations = ConcurrentHashMap<Int, String>() // port -> serviceId
    private val nextPort = AtomicLong(PORT_RANGE_START)

    // Persistence
    private val stateFile by lazy { File(ctx.filesDir, STATE_FILE) }
    private val lock = ReentrantReadWriteLock()

    // Callbacks
    private var onServiceRegistered: ((UnifiedService) -> Unit)? = null
    private var onServiceUnregistered: ((String) -> Unit)? = null
    private var onStateChanged: ((String, ServiceState) -> Unit)? = null

    init {
        loadState()
        // Register core Homedroid services
        registerCoreServices()
    }

    /** Register a callback for service registration events. */
    fun setOnServiceRegistered(callback: (UnifiedService) -> Unit) {
        onServiceRegistered = callback
    }

    /** Register a callback for service unregistration events. */
    fun setOnServiceUnregistered(callback: (String) -> Unit) {
        onServiceUnregistered = callback
    }

    /** Register a callback for state change events. */
    fun setOnStateChanged(callback: (String, ServiceState) -> Unit) {
        onStateChanged = callback
    }

    /** Register a new service. */
    @Throws(IllegalArgumentException::class)
    fun register(service: UnifiedService): Boolean {
        lock.writeLock().lock()
        try {
            // Validate
            validateService(service)

            // Check for conflicts
            if (services.containsKey(service.id)) {
                throw IllegalArgumentException("Service with ID '${service.id}' already exists")
            }

            // Check port conflicts
            for (portAlloc in service.ports) {
                if (portAlloc.externalPort != null) {
                    val port = portAlloc.externalPort!!
                    if (portAllocations.containsKey(port) && portAllocations[port] != service.id) {
                        throw IllegalArgumentException("Port $port already allocated to ${portAllocations[port]}")
                    }
                    if (RESERVED_PORTS.contains(port)) {
                        throw IllegalArgumentException("Port $port is reserved")
                    }
                }
            }

            // Auto-assign ports if needed
            val updatedService = autoAssignPorts(service)

            // Register
            services[updatedService.id] = updatedService
            states[updatedService.id] = ServiceState(serviceId = updatedService.id)

            // Reserve ports
            for (portAlloc in updatedService.ports) {
                if (portAlloc.externalPort != null) {
                    portAllocations[portAlloc.externalPort!!] = updatedService.id
                }
            }

            // Persist
            saveState()

            // Callback
            onServiceRegistered?.invoke(updatedService)

            Log.i(TAG, "Registered service: ${updatedService.id} (${updatedService.runtime.displayName()})")
            return true
        } finally {
            lock.writeLock().unlock()
        }
    }

    /** Unregister a service. */
    fun unregister(serviceId: String): Boolean {
        lock.writeLock().lock()
        try {
            val service = services.remove(serviceId) ?: return false
            states.remove(serviceId)

            // Release ports
            for (portAlloc in service.ports) {
                if (portAlloc.externalPort != null) {
                    portAllocations.remove(portAlloc.externalPort!!)
                }
            }

            saveState()
            onServiceUnregistered?.invoke(serviceId)
            Log.i(TAG, "Unregistered service: $serviceId")
            return true
        } finally {
            lock.writeLock().unlock()
        }
    }

    /** Update service definition. */
    @Throws(IllegalArgumentException::class)
    fun update(service: UnifiedService): Boolean {
        lock.writeLock().lock()
        try {
            val existing = services[service.id] ?: throw IllegalArgumentException("Service not found: ${service.id}")

            // Check port conflicts (excluding current service's ports)
            for (portAlloc in service.ports) {
                if (portAlloc.externalPort != null) {
                    val port = portAlloc.externalPort!!
                    val owner = portAllocations[port]
                    if (owner != null && owner != service.id) {
                        throw IllegalArgumentException("Port $port already allocated to $owner")
                    }
                }
            }

            // Release old ports, reserve new ones
            for (portAlloc in existing.ports) {
                if (portAlloc.externalPort != null) {
                    portAllocations.remove(portAlloc.externalPort!!)
                }
            }
            for (portAlloc in service.ports) {
                if (portAlloc.externalPort != null) {
                    portAllocations[portAlloc.externalPort!!] = service.id
                }
            }

            services[service.id] = service
            saveState()
            return true
        } finally {
            lock.writeLock().unlock()
        }
    }

    /** Get service by ID. */
    fun getService(serviceId: String): UnifiedService? {
        lock.readLock().lock()
        try {
            return services[serviceId]
        } finally {
            lock.readLock().unlock()
        }
    }

    /** Get all services. */
    fun getAllServices(): List<UnifiedService> {
        lock.readLock().lock()
        try {
            return services.values.toList()
        } finally {
            lock.readLock().unlock()
        }
    }

    /** Get services by runtime. */
    fun getServicesByRuntime(runtime: ServiceRuntime): List<UnifiedService> {
        lock.readLock().lock()
        try {
            return services.values.filter { it.runtime == runtime }.toList()
        } finally {
            lock.readLock().unlock()
        }
    }

    /** Get services by owner. */
    fun getServicesByOwner(owner: String): List<UnifiedService> {
        lock.readLock().lock()
        try {
            return services.values.filter { it.runtimeOwner == owner }.toList()
        } finally {
            lock.readLock().unlock()
        }
    }

    /** Get service state. */
    fun getState(serviceId: String): ServiceState? {
        lock.readLock().lock()
        try {
            return states[serviceId]
        } finally {
            lock.readLock().unlock()
        }
    }

    /** Update service state. */
    fun updateState(state: ServiceState): Boolean {
        lock.writeLock().lock()
        try {
            if (!services.containsKey(state.serviceId)) return false
            states[state.serviceId] = state
            onStateChanged?.invoke(state.serviceId, state)
            return true
        } finally {
            lock.writeLock().unlock()
        }
    }

    /** Get all states. */
    fun getAllStates(): List<ServiceState> {
        lock.readLock().lock()
        try {
            return states.values.toList()
        } finally {
            lock.readLock().unlock()
        }
    }

    /** Check if port is available. */
    fun isPortAvailable(port: Int, excludeServiceId: String? = null): Boolean {
        if (port in RESERVED_PORTS) return false
        val owner = portAllocations[port]
        return owner == null || owner == excludeServiceId
    }

    /** Allocate a free port automatically. */
    fun allocatePort(): Int {
        for (i in PORT_RANGE_START..PORT_RANGE_END) {
            if (isPortAvailable(i)) {
                // Tentatively reserve
                portAllocations[i] = "__pending__"
                return i
            }
        }
        throw IllegalStateException("No free ports available in range $PORT_RANGE_START-$PORT_RANGE_END")
    }

    /** Release a port. */
    fun releasePort(port: Int) {
        portAllocations.remove(port)
    }

    /** Confirm a pending port allocation. */
    fun confirmPort(port: Int, serviceId: String) {
        val current = portAllocations[port]
        if (current == "__pending__") {
            portAllocations[port] = serviceId
        }
    }

    /** Get port conflicts for a service. */
    fun getPortConflicts(service: UnifiedService): List<Int> {
        return service.ports.mapNotNull { portAlloc ->
            portAlloc.externalPort?.takeIf { port ->
                val owner = portAllocations[port]
                owner != null && owner != service.id
            }
        }
    }

    /** Validate service definition. */
    private fun validateService(service: UnifiedService) {
        require(service.id.isNotBlank()) { "Service ID is required" }
        require(service.id.matches("^[a-z0-9-]{1,64}$".toRegex())) { "Service ID must be lowercase alphanumeric with dashes, max 64 chars" }
        require(service.name.isNotBlank()) { "Service name is required" }
        require(service.runtime != null) { "Runtime is required" }
        require(service.runtimeOwner.isNotBlank()) { "Runtime owner is required" }

        // Validate ports
        for (portAlloc in service.ports) {
            require(portAlloc.internalPort > 0 && portAlloc.internalPort <= 65535) { "Invalid internal port: ${portAlloc.internalPort}" }
            portAlloc.externalPort?.let { ext ->
                require(ext > 0 && ext <= 65535) { "Invalid external port: $ext" }
                require(it !in RESERVED_PORTS || portAllocations[it] == service.id) { "Port $it is reserved" }
            }
        }

        // Validate dependencies
        for (dep in service.dependencies) {
            require(dep.serviceId.isNotBlank()) { "Dependency service ID is required" }
            if (dep.serviceId == service.id) {
                throw IllegalArgumentException("Service cannot depend on itself")
            }
        }
    }

    /** Auto-assign external ports if not specified. */
    private fun autoAssignPorts(service: UnifiedService): UnifiedService {
        var needsUpdate = false
        val updatedPorts = service.ports.map { portAlloc ->
            if (portAlloc.externalPort == null) {
                needsUpdate = true
                val assignedPort = allocatePort()
                PortAllocation(
                    internalPort = portAlloc.internalPort,
                    externalPort = assignedPort,
                    protocol = portAlloc.protocol,
                    bindAddress = portAlloc.bindAddress
                )
            } else {
                // Confirm the port
                confirmPort(portAlloc.externalPort!!, service.id)
                portAlloc
            }
        }
        return if (needsUpdate) service.copy(ports = needsUpdate) else service
    }

    /** Register core Homedroid services. */
    private fun registerCoreServices() {
        val coreServices = listOf(
            // SSH & SFTP
            UnifiedService(
                id = "ssh",
                name = "SSH & SFTP",
                description = "Shell and file transfer, public-key login only.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                ports = listOf(PortAllocation(internalPort = 8022, externalPort = 8022)),
                startupPolicy = StartupPolicy.AUTO,
                healthCheck = "tcp://127.0.0.1:8022",
                labels = mapOf("category" to "core")
            ),
            // Web hosting (Caddy)
            UnifiedService(
                id = "web",
                name = "Web hosting",
                description = "Caddy web server for ~/www and deployed sites.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                ports = listOf(PortAllocation(internalPort = 8080, externalPort = 8080)),
                startupPolicy = StartupPolicy.AUTO,
                healthCheck = "http://127.0.0.1:8080",
                labels = mapOf("category" to "core")
            ),
            // Cloudflare Tunnel
            UnifiedService(
                id = "tunnel",
                name = "Cloudflare Tunnel",
                description = "Publishes services on the internet, no port forwarding.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            ),
            // Tailscale
            UnifiedService(
                id = "tailscale",
                name = "Tailscale",
                description = "Private access from your own devices, anywhere.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            ),
            // IPCam
            UnifiedService(
                id = "camera",
                name = "IPCam",
                description = "Remote photos, video, flash, microphone and speaker announcements.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            ),
            // AI
            UnifiedService(
                id = "ai",
                name = "AI",
                description = "Chat and an OpenAI-compatible API for your other apps.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                ports = listOf(PortAllocation(internalPort = 8090, externalPort = 8090)),
                startupPolicy = StartupPolicy.MANUAL,
                healthCheck = "http://127.0.0.1:8090/health",
                labels = mapOf("category" to "core")
            ),
            // Wake on LAN
            UnifiedService(
                id = "wol",
                name = "Wake on LAN",
                description = "Wake computers at home from anywhere.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            ),
            // Cloudflare solver
            UnifiedService(
                id = "solver",
                name = "Cloudflare solver",
                description = "Passes Cloudflare's browser checks for Prowlarr.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            ),
            // Wi-Fi repeater
            UnifiedService(
                id = "repeater",
                name = "Wi-Fi repeater",
                description = "Share this phone's internet over its own Wi-Fi network.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                ports = listOf(
                    PortAllocation(internalPort = 8282, externalPort = 8282, protocol = "tcp"),
                    PortAllocation(internalPort = 8283, externalPort = 8283, protocol = "tcp"),
                    PortAllocation(internalPort = 8284, externalPort = 8284, protocol = "tcp")
                ),
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            ),
            // Network tools
            UnifiedService(
                id = "network",
                name = "Network tools",
                description = "Discovery, ping, traceroute, DNS, nmap, HTTP checks, whois, speed tests.",
                runtime = ServiceRuntime.NATIVE_ANDROID,
                runtimeOwner = "system",
                startupPolicy = StartupPolicy.MANUAL,
                labels = mapOf("category" to "core")
            )
        )

        for (service in coreServices) {
            try {
                register(service)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register core service ${service.id}: ${e.message}")
            }
        }
    }

    /** Load state from file. */
    private fun loadState() {
        if (!stateFile.exists()) return
        try {
            val json = JSONObject(stateFile.readText())
            // Load services
            json.optJSONArray("services")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = parseService(arr.getJSONObject(i))
                    services[s.id] = s
                }
            }
            // Load states
            json.optJSONArray("states")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val st = parseState(arr.getJSONObject(i))
                    states[st.serviceId] = st
                }
            }
            // Load port allocations
            json.optJSONObject("ports")?.let { obj ->
                obj.keys().forEach { key ->
                    portAllocations[key.toInt()] = obj.getString(key)
                }
            }
            Log.i(TAG, "Loaded ${services.size} services from registry")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load service registry: ${e.message}")
        }
    }

    /** Save state to file. */
    private fun saveState() {
        try {
            val json = JSONObject()
            json.put("services", services.values.map { it.toJson() })
            json.put("states", states.values.map { it.toJson() })
            json.put("ports", portAllocations.entries.associate { it.key.toString() to it.value })
            stateFile.writeText(json.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save service registry: ${e.message}")
        }
    }

    /** Parse service from JSON. */
    private fun parseService(obj: JSONObject): UnifiedService {
        val runtime = ServiceRuntime.valueOf(obj.getString("runtime"))
        val startupPolicy = StartupPolicy.valueOf(obj.optString("startupPolicy", "MANUAL"))
        val ports = obj.optJSONArray("ports")?.let { arr ->
            (0 until arr.length()).map { parsePort(arr.getJSONObject(it)) }
        } ?: emptyList()
        val volumes = obj.optJSONArray("volumes")?.let { arr ->
            (0 until arr.length()).map { parseVolume(arr.getJSONObject(it)) }
        } ?: emptyList()
        val dependencies = obj.optJSONArray("dependencies")?.let { arr ->
            (0 until arr.length()).map { parseDependency(arr.getJSONObject(it)) }
        } ?: emptyList()
        val resourceLimits = obj.optJSONObject("resourceLimits")?.let { parseResourceLimits(it) } ?: ResourceLimits()
        val labels = obj.optJSONObject("labels")?.let { parseStringMap(it) } ?: emptyMap()
        val annotations = obj.optJSONObject("annotations")?.let { parseStringMap(it) } ?: emptyMap()

        return UnifiedService(
            id = obj.getString("id"),
            name = obj.getString("name"),
            description = obj.getString("description"),
            runtime = runtime,
            runtimeOwner = obj.getString("runtimeOwner"),
            version = obj.optString("version", ""),
            runtimeVersion = obj.optString("runtimeVersion", ""),
            ports = ports,
            volumes = volumes,
            dataDir = obj.optString("dataDir", ""),
            configDir = obj.optString("configDir", ""),
            startupPolicy = startupPolicy,
            dependencies = dependencies,
            healthCheck = obj.optString("healthCheck", ""),
            resourceLimits = resourceLimits,
            labels = labels,
            annotations = annotations
        )
    }

    private fun parsePort(obj: JSONObject): PortAllocation = PortAllocation(
        internalPort = obj.getInt("internalPort"),
        externalPort = obj.optInt("externalPort").takeIf { it > 0 },
        protocol = obj.optString("protocol", "tcp"),
        bindAddress = obj.optString("bindAddress", "0.0.0.0")
    )

    private fun parseVolume(obj: JSONObject): VolumeMount = VolumeMount(
        hostPath = obj.getString("hostPath"),
        containerPath = obj.getString("containerPath"),
        readOnly = obj.optBoolean("readOnly", false),
        type = obj.optString("type", "bind")
    )

    private fun parseDependency(obj: JSONObject): ServiceDependency = ServiceDependency(
        serviceId = obj.getString("serviceId"),
        required = obj.optBoolean("required", true),
        condition = obj.optString("condition", "healthy")
    )

    private fun parseResourceLimits(obj: JSONObject): ResourceLimits = ResourceLimits(
        cpuMillis = obj.getLong("cpuMillis"),
        memoryBytes = obj.getLong("memoryBytes"),
        storageBytes = obj.getLong("storageBytes"),
        maxOpenFiles = obj.getInt("maxOpenFiles"),
        networkBandwidthKbps = obj.getLong("networkBandwidthKbps")
    )

    private fun parseStringMap(obj: JSONObject): Map<String, String> {
        return obj.keys().asSequence().associateWith { obj.getString(it) }
    }

    private fun parseState(obj: JSONObject): ServiceState {
        val health = ServiceHealth.valueOf(obj.getString("health"))
        return ServiceState(
            serviceId = obj.getString("serviceId"),
            health = health,
            pid = obj.optInt("pid", 0),
            startedAt = obj.optLong("startedAt", 0),
            stoppedAt = obj.optLong("stoppedAt", 0),
            restartCount = obj.optInt("restartCount", 0),
            lastError = obj.optString("lastError").takeIf { it.isNotBlank() },
            resourceUsage = obj.optJSONObject("resourceUsage")?.let { parseResourceUsage(it) } ?: ResourceUsage(),
            allocatedPorts = obj.optJSONArray("allocatedPorts")?.let { arr ->
                (0 until arr.length()).map { parsePort(arr.getJSONObject(it)) }
            } ?: emptyList(),
            metadata = obj.optJSONObject("metadata")?.let { parseStringMap(it) } ?: emptyMap()
        )
    }

    private fun parseResourceUsage(obj: JSONObject): ResourceUsage = ResourceUsage(
        cpuPercent = obj.getDouble("cpuPercent"),
        memoryBytes = obj.getLong("memoryBytes"),
        storageBytes = obj.getLong("storageBytes"),
        networkRxBytes = obj.getLong("networkRxBytes"),
        networkTxBytes = obj.getLong("networkTxBytes"),
        openFiles = obj.getInt("openFiles"),
        timestamp = obj.getLong("timestamp")
    )
}

/** Extension for JSON array conversion. */
fun List<UnifiedService>.toJsonArray(): org.json.JSONArray = org.json.JSONArray(this.map { it.toJson() })
fun List<ServiceState>.toJsonArray(): org.json.JSONArray = org.json.JSONArray(this.map { it.toJson() })
fun List<PortAllocation>.toJsonArray(): org.json.JSONArray = org.json.JSONArray(this.map { it.toJson() })
fun List<ServiceDependency>.toJsonArray(): org.json.JSONArray = org.json.JSONArray(this.map { it.toJson() })