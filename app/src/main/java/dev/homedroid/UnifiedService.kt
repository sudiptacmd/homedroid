package dev.homedroid

import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Health status of a service.
 */
enum class ServiceHealth {
    /** Service is running and responding to health checks */
    HEALTHY,
    /** Service is running but degraded (e.g., high load, partial failure) */
    DEGRADED,
    /** Service is not running (stopped, crashed, not started) */
    UNHEALTHY,
    /** Health check failed or service not responding */
    UNKNOWN,
    /** Service is starting up */
    STARTING,
    /** Service is stopping */
    STOPPING
}

fun ServiceHealth.displayName(): String = when (this) {
    HEALTHY -> "Healthy"
    DEGRADED -> "Degraded"
    UNHEALTHY -> "Unhealthy"
    UNKNOWN -> "Unknown"
    STARTING -> "Starting"
    STOPPING -> "Stopping"
    else -> "Unknown"
}

/**
 * Startup policy for a service.
 */
enum class StartupPolicy {
    /** Start automatically when server starts */
    AUTO,
    /** Start manually only */
    MANUAL,
    /** Start only when dependencies are met */
    ON_DEMAND,
    /** Disabled — never start automatically */
    DISABLED
}

/**
 * Resource limits for a service.
 */
data class ResourceLimits(
    val cpuMillis: Long = 0,              // CPU time in millicores (0 = unlimited)
    val memoryBytes: Long = 0,            // Memory limit in bytes (0 = unlimited)
    val storageBytes: Long = 0,           // Storage quota in bytes (0 = unlimited)
    val maxOpenFiles: Int = 0,            // Max file descriptors (0 = system default)
    val networkBandwidthKbps: Long = 0    // Network bandwidth limit (0 = unlimited)
) {
    fun toJson(): JSONObject = JSONObject()
        .put("cpuMillis", cpuMillis)
        .put("memoryBytes", memoryBytes)
        .put("storageBytes", storageBytes)
        .put("maxOpenFiles", maxOpenFiles)
        .put("networkBandwidthKbps", networkBandwidthKbps)
}

/**
 * Port allocation for a service.
 */
data class PortAllocation(
    val internalPort: Int,                // Port inside container/runtime
    val externalPort: Int? = null,        // Mapped external port (null = auto-assign)
    val protocol: String = "tcp",         // tcp, udp, or both
    val bindAddress: String = "0.0.0.0"   // Bind address
) {
    fun toJson(): JSONObject = JSONObject()
        .put("internalPort", internalPort)
        .put("externalPort", externalPort ?: JSONObject.NULL)
        .put("protocol", protocol)
        .put("bindAddress", bindAddress)
}

/**
 * Volume mount for a service.
 */
data class VolumeMount(
    val hostPath: String,                 // Path on host
    val containerPath: String,            // Path inside container/runtime
    val readOnly: Boolean = false,        // Read-only mount
    val type: String = "bind"             // bind, volume, tmpfs
) {
    fun toJson(): JSONObject = JSONObject()
        .put("hostPath", hostPath)
        .put("containerPath", containerPath)
        .put("readOnly", readOnly)
        .put("type", type)
}

/**
 * Dependency on another service.
 */
data class ServiceDependency(
    val serviceId: String,                // ID of dependent service
    val required: Boolean = true,         // Hard dependency (required) vs soft (optional)
    val condition: String = "healthy"     // healthy, started, completed
) {
    fun toJson(): JSONObject = JSONObject()
        .put("serviceId", serviceId)
        .put("required", required)
        .put("condition", condition)
}

/**
 * Unified service model — single source of truth for all services
 * regardless of runtime (Native, PRoot, Kiri, VM).
 */
data class UnifiedService(
    val id: String,                       // Unique identifier (e.g., "jellyfin", "kiri-nginx")
    val name: String,                     // Display name (e.g., "Jellyfin")
    val description: String,              // Human-readable description
    val runtime: ServiceRuntime,          // Execution environment
    val runtimeOwner: String = "system",  // Who manages this: "system", "user", "kiri"
    val version: String = "",             // Service version (e.g., "10.9.8")
    val runtimeVersion: String = "",      // Runtime version (e.g., "kiri-0.1.0", "alpine-3.24")

    // Network
    val ports: List<PortAllocation> = emptyList(),

    // Storage
    val volumes: List<VolumeMount> = emptyList(),
    val dataDir: String = "",             // Primary data directory
    val configDir: String = "",           // Configuration directory

    // Lifecycle
    val startupPolicy: StartupPolicy = StartupPolicy.MANUAL,
    val dependencies: List<ServiceDependency> = emptyList(),
    val healthCheck: String = "",         // Health check command/endpoint

    // Resources
    val resourceLimits: ResourceLimits = ResourceLimits(),

    // Metadata
    val labels: Map<String, String> = emptyMap(),     // User-defined labels
    val annotations: Map<String, String> = emptyMap() // System annotations

) {
    /** Unique key for this service instance. */
    val instanceKey: String
        get() = "$runtimeOwner/$id"

    /** Whether this service is a core system service. */
    val isCore: Boolean
        get() = runtimeOwner == "system"

    /** Convert to JSON for API/storage. */
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", description)
        .put("runtime", runtime.name)
        .put("runtimeDisplay", runtime.displayName())
        .put("runtimeOwner", runtimeOwner)
        .put("version", version)
        .put("runtimeVersion", runtimeVersion)
        .put("ports", ports.map { it.toJson() })
        .put("volumes", volumes.map { it.toJson() })
        .put("dataDir", dataDir)
        .put("configDir", configDir)
        .put("startupPolicy", startupPolicy.name)
        .put("dependencies", dependencies.map { it.toJson() })
        .put("healthCheck", healthCheck)
        .put("resourceLimits", resourceLimits.toJson())
        .put("labels", labels)
        .put("annotations", annotations)

    /** Create a copy with updated fields. */
    fun copy(
        id: String = this.id,
        name: String = this.name,
        description: String = this.description,
        runtime: ServiceRuntime = this.runtime,
        runtimeOwner: String = this.runtimeOwner,
        version: String = this.version,
        runtimeVersion: String = this.runtimeVersion,
        ports: List<PortAllocation> = this.ports,
        volumes: List<VolumeMount> = this.volumes,
        dataDir: String = this.dataDir,
        configDir: String = this.configDir,
        startupPolicy: StartupPolicy = this.startupPolicy,
        dependencies: List<ServiceDependency> = this.dependencies,
        healthCheck: String = this.healthCheck,
        resourceLimits: ResourceLimits = this.resourceLimits,
        labels: Map<String, String> = this.labels,
        annotations: Map<String, String> = this.annotations
    ) = UnifiedService(
        id = id, name = name, description = description, runtime = runtime,
        runtimeOwner = runtimeOwner, version = version, runtimeVersion = runtimeVersion,
        ports = ports, volumes = volumes, dataDir = dataDir, configDir = configDir,
        startupPolicy = startupPolicy, dependencies = dependencies, healthCheck = healthCheck,
        resourceLimits = resourceLimits, labels = labels, annotations = annotations
    )
}

/**
 * Service state — runtime information about a running/stopped service.
 */
data class ServiceState(
    val serviceId: String,
    val health: ServiceHealth = ServiceHealth.UNKNOWN,
    val pid: Int = 0,
    val startedAt: Long = 0,
    val stoppedAt: Long = 0,
    val restartCount: Int = 0,
    val lastError: String? = null,
    val resourceUsage: ResourceUsage = ResourceUsage(),
    val allocatedPorts: List<PortAllocation> = emptyList(),
    val metadata: Map<String, String> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("serviceId", serviceId)
        .put("health", health.name)
        .put("healthDisplay", health.displayName())
        .put("pid", pid)
        .put("startedAt", startedAt)
        .put("stoppedAt", stoppedAt)
        .put("restartCount", restartCount)
        .put("lastError", lastError ?: JSONObject.NULL)
        .put("resourceUsage", resourceUsage.toJson())
        .put("allocatedPorts", allocatedPorts.map { it.toJson() })
        .put("metadata", metadata)
}

/**
 * Current resource usage of a service.
 */
data class ResourceUsage(
    val cpuPercent: Double = 0.0,
    val memoryBytes: Long = 0,
    val storageBytes: Long = 0,
    val networkRxBytes: Long = 0,
    val networkTxBytes: Long = 0,
    val openFiles: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("cpuPercent", cpuPercent)
        .put("memoryBytes", memoryBytes)
        .put("storageBytes", storageBytes)
        .put("networkRxBytes", networkRxBytes)
        .put("networkTxBytes", networkTxBytes)
        .put("openFiles", openFiles)
        .put("timestamp", timestamp)
}

/**
 * Service registration request.
 */
data class ServiceRegistration(
    val service: UnifiedService,
    val desiredState: ServiceState = ServiceState(serviceId = "")
) {
    fun toJson(): JSONObject = JSONObject()
        .put("service", service.toJson())
        .put("desiredState", desiredState.toJson())
}