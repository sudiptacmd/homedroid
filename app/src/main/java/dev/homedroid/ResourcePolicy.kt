package dev.homedroid

import org.json.JSONObject

/**
 * Resource policy configuration for a service or globally.
 * Defines limits, thresholds, and actions for resource management.
 */
data class ResourcePolicy(
    /** Maximum CPU allocation in millicores (1000 = 1 core). 0 = unlimited. */
    val maxCpuMillis: Long = 0,

    /** Maximum memory in bytes. 0 = unlimited. */
    val maxMemoryBytes: Long = 0,

    /** Maximum storage in bytes. 0 = unlimited. */
    val maxStorageBytes: Long = 0,

    /** Maximum open file descriptors. 0 = system default. */
    val maxOpenFiles: Int = 0,

    /** Maximum network bandwidth in kbps. 0 = unlimited. */
    val maxNetworkKbps: Long = 0,

    /** CPU usage warning threshold (0-100). 0 = disabled. */
    val cpuWarningPercent: Double = 80.0,

    /** CPU usage critical threshold (0-100). 0 = disabled. */
    val cpuCriticalPercent: Double = 95.0,

    /** Memory usage warning threshold (0-100). 0 = disabled. */
    val memoryWarningPercent: Double = 80.0,

    /** Memory usage critical threshold (0-100). 0 = disabled. */
    val memoryCriticalPercent: Double = 95.0,

    /** Storage usage warning threshold (0-100). 0 = disabled. */
    val storageWarningPercent: Double = 80.0,

    /** Storage usage critical threshold (0-100). 0 = disabled. */
    val storageCriticalPercent: Double = 95.0,

    /** Temperature warning threshold in Celsius. 0 = disabled. */
    val tempWarningCelsius: Double = 45.0,

    /** Temperature critical threshold in Celsius. 0 = disabled. */
    val tempCriticalCelsius: Double = 55.0,

    /** Battery level warning threshold (0-100). 0 = disabled. */
    val batteryWarningPercent: Int = 20,

    /** Battery level critical threshold (0-100). 0 = disabled. */
    val batteryCriticalPercent: Int = 10,

    /** Action when warning threshold exceeded: "notify", "throttle", "stop" */
    val warningAction: String = "notify",

    /** Action when critical threshold exceeded: "notify", "throttle", "stop", "restart" */
    val criticalAction: String = "throttle",

    /** Enable automatic enforcement of limits. */
    val enforceLimits: Boolean = true,

    /** Monitoring interval in seconds. */
    val monitoringIntervalSec: Int = 30,

    /** Number of consecutive violations before action. */
    val violationCountBeforeAction: Int = 3,

    /** Whether this policy is enabled. */
    val enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("maxCpuMillis", maxCpuMillis)
        .put("maxMemoryBytes", maxMemoryBytes)
        .put("maxStorageBytes", maxStorageBytes)
        .put("maxOpenFiles", maxOpenFiles)
        .put("maxNetworkKbps", maxNetworkKbps)
        .put("cpuWarningPercent", cpuWarningPercent)
        .put("cpuCriticalPercent", cpuCriticalPercent)
        .put("memoryWarningPercent", memoryWarningPercent)
        .put("memoryCriticalPercent", memoryCriticalPercent)
        .put("storageWarningPercent", storageWarningPercent)
        .put("storageCriticalPercent", storageCriticalPercent)
        .put("tempWarningCelsius", tempWarningCelsius)
        .put("tempCriticalCelsius", tempCriticalCelsius)
        .put("batteryWarningPercent", batteryWarningPercent)
        .put("batteryCriticalPercent", batteryCriticalPercent)
        .put("warningAction", warningAction)
        .put("criticalAction", criticalAction)
        .put("enforceLimits", enforceLimits)
        .put("monitoringIntervalSec", monitoringIntervalSec)
        .put("violationCountBeforeAction", violationCountBeforeAction)
        .put("enabled", enabled)

    companion object {
        /** Default policy for system services. */
        fun systemDefault(): ResourcePolicy = ResourcePolicy(
            maxCpuMillis = 0,
            maxMemoryBytes = 0,
            maxStorageBytes = 0,
            cpuWarningPercent = 80.0,
            cpuCriticalPercent = 95.0,
            memoryWarningPercent = 80.0,
            memoryCriticalPercent = 95.0,
            storageWarningPercent = 80.0,
            storageCriticalPercent = 95.0,
            tempWarningCelsius = 45.0,
            tempCriticalCelsius = 55.0,
            batteryWarningPercent = 20,
            batteryCriticalPercent = 10,
            warningAction = "notify",
            criticalAction = "throttle",
            enforceLimits = true,
            monitoringIntervalSec = 30,
            violationCountBeforeAction = 3,
            enabled = true
        )

        /** Default policy for user applications. */
        fun userDefault(): ResourcePolicy = ResourcePolicy(
            maxCpuMillis = 50000,      // 50% of one core
            maxMemoryBytes = 512L * 1024 * 1024,  // 512 MB
            maxStorageBytes = 2L * 1024 * 1024 * 1024, // 2 GB
            cpuWarningPercent = 70.0,
            cpuCriticalPercent = 90.0,
            memoryWarningPercent = 70.0,
            memoryCriticalPercent = 90.0,
            storageWarningPercent = 75.0,
            storageCriticalPercent = 90.0,
            tempWarningCelsius = 45.0,
            tempCriticalCelsius = 55.0,
            batteryWarningPercent = 25,
            batteryCriticalPercent = 15,
            warningAction = "notify",
            criticalAction = "throttle",
            enforceLimits = true,
            monitoringIntervalSec = 30,
            violationCountBeforeAction = 3,
            enabled = true
        )

        /** Strict policy for containers. */
        fun containerDefault(): ResourcePolicy = ResourcePolicy(
            maxCpuMillis = 25000,      // 25% of one core
            maxMemoryBytes = 256L * 1024 * 1024,  // 256 MB
            maxStorageBytes = 1L * 1024 * 1024 * 1024, // 1 GB
            cpuWarningPercent = 60.0,
            cpuCriticalPercent = 80.0,
            memoryWarningPercent = 60.0,
            memoryCriticalPercent = 80.0,
            storageWarningPercent = 70.0,
            storageCriticalPercent = 85.0,
            tempWarningCelsius = 45.0,
            tempCriticalCelsius = 55.0,
            batteryWarningPercent = 30,
            batteryCriticalPercent = 20,
            warningAction = "throttle",
            criticalAction = "stop",
            enforceLimits = true,
            monitoringIntervalSec = 15,
            violationCountBeforeAction = 2,
            enabled = true
        )

        /** Parse from JSON. */
        fun fromJson(obj: org.json.JSONObject): ResourcePolicy = ResourcePolicy(
            maxCpuMillis = obj.optLong("maxCpuMillis", 0),
            maxMemoryBytes = obj.optLong("maxMemoryBytes", 0),
            maxStorageBytes = obj.optLong("maxStorageBytes", 0),
            maxOpenFiles = obj.optInt("maxOpenFiles", 0),
            maxNetworkKbps = obj.optLong("maxNetworkKbps", 0),
            cpuWarningPercent = obj.optDouble("cpuWarningPercent", 80.0),
            cpuCriticalPercent = obj.optDouble("cpuCriticalPercent", 95.0),
            memoryWarningPercent = obj.optDouble("memoryWarningPercent", 80.0),
            memoryCriticalPercent = obj.optDouble("memoryCriticalPercent", 95.0),
            storageWarningPercent = obj.optDouble("storageWarningPercent", 80.0),
            storageCriticalPercent = obj.optDouble("storageCriticalPercent", 95.0),
            tempWarningCelsius = obj.optDouble("tempWarningCelsius", 45.0),
            tempCriticalCelsius = obj.optDouble("tempCriticalCelsius", 55.0),
            batteryWarningPercent = obj.optInt("batteryWarningPercent", 20),
            batteryCriticalPercent = obj.optInt("batteryCriticalPercent", 10),
            warningAction = obj.optString("warningAction", "notify"),
            criticalAction = obj.optString("criticalAction", "throttle"),
            enforceLimits = obj.optBoolean("enforceLimits", true),
            monitoringIntervalSec = obj.optInt("monitoringIntervalSec", 30),
            violationCountBeforeAction = obj.optInt("violationCountBeforeAction", 3),
            enabled = obj.optBoolean("enabled", true)
        )
    }
}

/**
 * Resource violation event.
 */
enum class ViolationType {
    CPU_WARNING, CPU_CRITICAL,
    MEMORY_WARNING, MEMORY_CRITICAL,
    STORAGE_WARNING, STORAGE_CRITICAL,
    TEMP_WARNING, TEMP_CRITICAL,
    BATTERY_WARNING, BATTERY_CRITICAL,
    NETWORK_WARNING, NETWORK_CRITICAL
}

data class ResourceViolation(
    val serviceId: String,
    val type: ViolationType,
    val currentValue: Double,
    val threshold: Double,
    val timestamp: Long = System.currentTimeMillis(),
    val count: Int = 1
) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject()
        .put("serviceId", serviceId)
        .put("type", type.name)
        .put("currentValue", currentValue)
        .put("threshold", threshold)
        .put("timestamp", timestamp)
        .put("count", count)
}

/**
 * Resource usage snapshot for a service.
 */
data class ServiceResourceSnapshot(
    val serviceId: String,
    val cpuPercent: Double = 0.0,
    val cpuMillis: Long = 0,
    val memoryBytes: Long = 0,
    val storageBytes: Long = 0,
    val networkRxBytes: Long = 0,
    val networkTxBytes: Long = 0,
    val openFiles: Int = 0,
    val temperatureCelsius: Double = 0.0,
    val timestamp: Long = System.currentTimeMillis()
) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject()
        .put("serviceId", serviceId)
        .put("cpuPercent", cpuPercent)
        .put("cpuMillis", cpuMillis)
        .put("memoryBytes", memoryBytes)
        .put("storageBytes", storageBytes)
        .put("networkRxBytes", networkRxBytes)
        .put("networkTxBytes", networkTxBytes)
        .put("openFiles", openFiles)
        .put("temperatureCelsius", temperatureCelsius)
        .put("timestamp", timestamp)

    /** Check if any warning thresholds exceeded. */
    fun checkWarnings(policy: ResourcePolicy): List<ResourceViolation> {
        val violations = mutableListOf<ResourceViolation>()
        if (policy.cpuWarningPercent > 0 && cpuPercent >= policy.cpuWarningPercent) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.CPU_WARNING, cpuPercent, policy.cpuWarningPercent))
        }
        if (policy.cpuCriticalPercent > 0 && cpuPercent >= policy.cpuCriticalPercent) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.CPU_CRITICAL, cpuPercent, policy.cpuCriticalPercent))
        }
        if (policy.maxMemoryBytes > 0 && policy.memoryWarningPercent > 0) {
            val memPercent = (memoryBytes * 100.0) / policy.maxMemoryBytes
            if (memPercent >= policy.memoryWarningPercent) {
                violations.add(ResourceViolation(this.serviceId, ViolationType.MEMORY_WARNING, memPercent, policy.memoryWarningPercent))
            }
            if (memPercent >= policy.memoryCriticalPercent) {
                violations.add(ResourceViolation(this.serviceId, ViolationType.MEMORY_CRITICAL, memPercent, policy.memoryCriticalPercent))
            }
        }
        if (policy.maxStorageBytes > 0 && policy.storageWarningPercent > 0) {
            val storagePercent = (storageBytes * 100.0) / policy.maxStorageBytes
            if (storagePercent >= policy.storageWarningPercent) {
                violations.add(ResourceViolation(this.serviceId, ViolationType.STORAGE_WARNING, storagePercent, policy.storageWarningPercent))
            }
            if (storagePercent >= policy.storageCriticalPercent) {
                violations.add(ResourceViolation(this.serviceId, ViolationType.STORAGE_CRITICAL, storagePercent, policy.storageCriticalPercent))
            }
        }
        if (policy.tempWarningCelsius > 0 && temperatureCelsius >= policy.tempWarningCelsius) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.TEMP_WARNING, temperatureCelsius, policy.tempWarningCelsius))
        }
        if (policy.tempCriticalCelsius > 0 && temperatureCelsius >= policy.tempCriticalCelsius) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.TEMP_CRITICAL, temperatureCelsius, policy.tempCriticalCelsius))
        }
        return violations
    }

    /** Check if any hard limits exceeded. */
    fun checkLimits(policy: ResourcePolicy): List<ResourceViolation> {
        val violations = mutableListOf<ResourceViolation>()
        if (policy.maxCpuMillis > 0 && cpuMillis > policy.maxCpuMillis) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.CPU_CRITICAL, cpuMillis.toDouble(), policy.maxCpuMillis.toDouble()))
        }
        if (policy.maxMemoryBytes > 0 && memoryBytes > policy.maxMemoryBytes) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.MEMORY_CRITICAL, memoryBytes.toDouble(), policy.maxMemoryBytes.toDouble()))
        }
        if (policy.maxStorageBytes > 0 && storageBytes > policy.maxStorageBytes) {
            violations.add(ResourceViolation(this.serviceId, ViolationType.STORAGE_CRITICAL, storageBytes.toDouble(), policy.maxStorageBytes.toDouble()))
        }
        return violations
    }
}