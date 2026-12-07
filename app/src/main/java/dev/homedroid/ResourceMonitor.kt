package dev.homedroid

import android.content.Context
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Central resource monitor for all services.
 * Monitors CPU, memory, storage, temperature, battery, and network.
 * Enforces resource policies and triggers actions on violations.
 */
class ResourceMonitor(private val ctx: Context) {

    companion object {
        private const val TAG = "ResourceMonitor"
        private const val POLICY_FILE = "resource-policies.json"
        private const val VIOLATIONS_FILE = "resource-violations.json"
        private const val SNAPSHOT_FILE = "resource-snapshots.json"
        private const val DEFAULT_INTERVAL_SEC = 30
        private const val MAX_SNAPSHOTS_PER_SERVICE = 100
        private const val MAX_VIOLATIONS_HISTORY = 1000
    }

    private val serviceRegistry = ServiceRegistry(ctx)
    private val policies = ConcurrentHashMap<String, ResourcePolicy>()
    private val snapshots = ConcurrentHashMap<String, MutableList<ServiceResourceSnapshot>>()
    private val violations = ConcurrentHashMap<String, MutableList<ResourceViolation>>()
    private val violationCounts = ConcurrentHashMap<String, Int>()

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val policyFile by lazy { File(ctx.getFilesDir, POLICY_FILE) }
    private val violationsFile by lazy { File(ctx.getFilesDir, VIOLATIONS_FILE) }
    private val snapshotFile by lazy { File(ctx.getFilesDir, SNAPSHOT_FILE) }

    @Volatile private var running = false
    @Volatile private var intervalSec = DEFAULT_INTERVAL_SEC

    // Callbacks
    private var onViolation: ((ResourceViolation) -> Unit)? = null
    private var onActionTaken: ((String, ResourcePolicy.WarningAction) -> Unit)? = null
    private var onSnapshot: ((ServiceResourceSnapshot) -> Unit)? = null

    init {
        loadPolicies()
        loadViolations()
    }

    /** Set callback for violation events. */
    fun setOnViolation(callback: (ResourceViolation) -> Unit) {
        onViolation = callback
    }

    /** Set callback for enforcement actions. */
    fun setOnActionTaken(callback: (String, String) -> Unit) {
        onActionTaken = callback
    }

    /** Set callback for snapshot updates. */
    fun setOnSnapshot(callback: (ServiceResourceSnapshot) -> Unit) {
        onSnapshot = callback
    }

    /** Start monitoring. */
    fun start(intervalSec: Int = DEFAULT_INTERVAL_SEC) {
        if (running) return
        this.intervalSec = intervalSec
        running = true

        // Initial collection
        collectAndCheck()

        // Schedule periodic monitoring
        scheduler.scheduleAtFixedRate(
            { if (running) collectAndCheck() },
            intervalSec,
            intervalSec,
            TimeUnit.SECONDS
        )

        Log.i(TAG, "Resource monitor started with ${intervalSec}s interval")
    }

    /** Stop monitoring. */
    fun stop() {
        running = false
        scheduler.shutdown()
        try {
            scheduler.awaitTermination(5, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        Log.i(TAG, "Resource monitor stopped")
    }

    /** Register a service with its resource policy. */
    fun registerService(serviceId: String, policy: ResourcePolicy) {
        policies[serviceId] = policy
        snapshots[serviceId] = mutableListOf()
        violations[serviceId] = mutableListOf()
        violationCounts[serviceId] = 0
        savePolicies()
    }

    /** Unregister a service. */
    fun unregisterService(serviceId: String) {
        policies.remove(serviceId)
        snapshots.remove(serviceId)
        violations.remove(serviceId)
        violationCounts.remove(serviceId)
        savePolicies()
    }

    /** Update policy for a service. */
    fun updatePolicy(serviceId: String, policy: ResourcePolicy) {
        policies[serviceId] = policy
        savePolicies()
    }

    /** Get policy for a service. */
    fun getPolicy(serviceId: String): ResourcePolicy? = policies[serviceId]

    /** Get all policies. */
    fun getAllPolicies(): Map<String, ResourcePolicy> = policies.toMap()

    /** Get recent snapshots for a service. */
    fun getSnapshots(serviceId: String, limit: Int = 50): List<ServiceResourceSnapshot> {
        return snapshots[serviceId]?.takeLast(limit) ?: emptyList()
    }

    /** Get all violations for a service. */
    fun getViolations(serviceId: String, limit: Int = 100): List<ResourceViolation> {
        return violations[serviceId]?.takeLast(limit) ?: emptyList()
    }

    /** Get all violations across all services. */
    fun getAllViolations(limit: Int = 200): List<ResourceViolation> {
        return violations.values.flatMap { it.takeLast(limit) }
            .sortedByDescending { it.timestamp }
            .take(limit)
    }

    /** Get violation counts per service. */
    fun getViolationCounts(): Map<String, Int> = violationCounts.toMap()

    /** Acknowledge a violation (reset count). */
    fun acknowledgeViolation(serviceId: String, violationType: ResourcePolicy.ViolationType) {
        val key = "$serviceId:${violationType.name}"
        violationCounts[key] = 0
    }

    /** Force collection and check. */
    fun collectAndCheck() {
        if (!running) return

        try {
            // Collect system-wide metrics
            val device = Device(ctx)
            val battery = getBatteryInfo()
            val temp = getTemperature()

            // Collect per-service metrics
            for (serviceId in policies.keys) {
                val policy = policies[serviceId] ?: continue
                if (!policy.enabled) continue

                val snapshot = collectServiceSnapshot(serviceId, policy, device, battery, temp)
                if (snapshot != null) {
                    recordSnapshot(serviceId, snapshot)
                    checkAndEnforce(serviceId, snapshot, policy)
                }
            }

            // Cleanup old data
            cleanupOldData()

        } catch (e: Exception) {
            Log.w(TAG, "Error during resource collection: ${e.message}")
        }
    }

    /** Collect metrics for a single service. */
    private fun collectServiceSnapshot(
        serviceId: String,
        policy: ResourcePolicy,
        device: Device,
        battery: BatteryInfo,
        temperature: Double
    ): ServiceResourceSnapshot? {
        val state = serviceRegistry.getState(serviceId)
        if (state == null) return null

        // Get process-specific metrics if possible
        val (cpuPercent, cpuMillis) = getProcessCpu(serviceId, state.pid)
        val memoryBytes = getProcessMemory(state.pid)
        val (storageBytes, openFiles) = getServiceStorageAndFiles(serviceId)

        return ServiceResourceSnapshot(
            serviceId = serviceId,
            cpuPercent = cpuPercent,
            cpuMillis = cpuMillis,
            memoryBytes = memoryBytes,
            storageBytes = storageBytes,
            networkRxBytes = 0L, // Would need per-service network stats
            networkTxBytes = 0L,
            openFiles = openFiles,
            temperatureCelsius = temperature,
            timestamp = System.currentTimeMillis()
        )
    }

    private fun recordSnapshot(serviceId: String, snapshot: ServiceResourceSnapshot) {
        val list = snapshots.getOrPut(serviceId) { mutableListOf() }
        list.add(snapshot)
        // Keep only recent snapshots
        if (list.size > MAX_SNAPSHOTS_PER_SERVICE) {
            list.removeRange(0, list.size - MAX_SNAPSHOTS_PER_SERVICE)
        }
        onSnapshot?.invoke(snapshot)
        saveSnapshots()
    }

    private fun checkAndEnforce(serviceId: String, snapshot: ServiceResourceSnapshot, policy: ResourcePolicy) {
        // Check warning thresholds
        val warningViolations = snapshot.checkWarnings(policy)
        for (v in warningViolations) {
            handleViolation(v, isCritical = false)
        }

        // Check critical thresholds
        val criticalViolations = snapshot.checkWarnings(policy).filter { it.type.name.endsWith("_CRITICAL") }
        for (v in criticalViolations) {
            handleViolation(v, isCritical = true)
        }

        // Check hard limits
        val limitViolations = snapshot.checkLimits(policy)
        for (v in limitViolations) {
            handleViolation(v, isCritical = true)
        }
    }

    private fun handleViolation(violation: ResourceViolation, isCritical: Boolean) {
        val serviceId = violation.serviceId
        val key = "$serviceId:${violation.type.name}"

        // Increment violation count
        val count = violationCounts.getOrDefault(key, 0) + 1
        violationCounts[key] = count
        val updatedViolation = violation.copy(count = count)

        // Record violation
        val list = violations.getOrPut(serviceId) { mutableListOf() }
        list.add(updatedViolation)
        if (list.size > MAX_VIOLATIONS_HISTORY) {
            list.removeRange(0, list.size - MAX_VIOLATIONS_HISTORY)
        }
        saveViolations()

        // Callback
        onViolation?.invoke(updatedViolation)

        // Check if action needed
        val policy = policies[serviceId] ?: return
        if (count >= policy.violationCountBeforeAction) {
            val action = if (isCritical) policy.criticalAction else policy.warningAction
            takeAction(serviceId, action, violation)
            // Reset count after action
            violationCounts[key] = 0
        }
    }

    private fun takeAction(serviceId: String, action: String, violation: ResourceViolation) {
        Log.w(TAG, "Taking action '$action' for $serviceId: ${violation.type} (count: ${violation.count})")

        when (action) {
            "notify" -> {
                Log.i(TAG, "NOTIFY: $serviceId violated ${violation.type} (${violation.currentValue} >= ${violation.threshold})")
            }
            "throttle" -> {
                throttleService(serviceId)
            }
            "stop" -> {
                stopService(serviceId)
            }
            "restart" -> {
                restartService(serviceId)
            }
        }

        onActionTaken?.invoke(serviceId, action)
    }

    private fun throttleService(serviceId: String) {
        // In a real implementation, this would use cgroups or similar to limit CPU/memory
        // For now, just log and notify
        Log.i(TAG, "Throttling service: $serviceId (not fully implemented)")
        // Could send signal to process, adjust cgroup limits, etc.
    }

    private fun stopService(serviceId: String) {
        val service = serviceRegistry.getService(serviceId)
        if (service != null) {
            // Update state to stopping
            val state = ServiceState(serviceId = serviceId, health = ServiceHealth.STOPPING)
            serviceRegistry.updateState(state)
            // Actual stop would depend on runtime
            Log.w(TAG, "STOP requested for service: $serviceId")
        }
    }

    private fun restartService(serviceId: String) {
        Log.w(TAG, "RESTART requested for service: $serviceId")
        // Would trigger restart via service registry or supervisor
    }

    /** Get device battery info. */
    private fun getBatteryInfo(): BatteryInfo {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS) == BatteryManager.BATTERY_STATUS_CHARGING
        val temp = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_TEMPERATURE) / 10.0
        val health = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_HEALTH)
        val plugged = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_PLUGGED)
        val voltage = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_VOLTAGE)
        val current = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        return BatteryInfo(level, charging, temp, health, plugged, voltage, current)
    }

    /** Get system temperature. */
    private fun getTemperature(): Double {
        // Try multiple sources
        return try {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_TEMPERATURE) / 10.0
        } catch (e: Exception) {
            25.0 // Default
        }
    }

    /** Get CPU usage for a process. */
    private fun getProcessCpu(serviceId: String, pid: Int): Pair<Double, Long> {
        if (pid <= 0) return 0.0 to 0L
        try {
            // Read /proc/[pid]/stat
            val statFile = File("/proc/$pid/stat")
            if (statFile.exists()) {
                val content = statFile.readText()
                val parts = content.split(" ")
                if (parts.size >= 17) {
                    val utime = parts[13].toLong()
                    val stime = parts[14].toLong()
                    val totalTime = utime + stime
                    // This is a simplified calculation
                    // Real implementation would track over time
                    return 0.0 to totalTime * 10000 // Convert to microseconds
                }
            }
        } catch (e: Exception) {
            // Ignore
        }
        return 0.0 to 0L
    }

    /** Get process memory usage. */
    private fun getProcessMemory(pid: Int): Long {
        if (pid <= 0) return 0L
        try {
            val statmFile = File("/proc/$pid/statm")
            if (statmFile.exists()) {
                val content = statmFile.readText().trim()
                val parts = content.split(" ")
                if (parts.size >= 2) {
                    val pages = parts[1].toLong() // Resident pages
                    val pageSize = 4096L // Assume 4KB pages
                    return pages * pageSize
                }
            }
        } catch (e: Exception) {
            // Ignore
        }
        return 0L
    }

    private fun getServiceStorageAndFiles(serviceId: String): Pair<Long, Int> {
        val service = serviceRegistry.getService(serviceId)
        if (service == null) return 0L to 0

        var totalStorage = 0L
        var totalFiles = 0

        // Check data directory
        if (service.dataDir.isNotBlank()) {
            val dir = File(service.dataDir)
            if (dir.exists()) {
                totalStorage += getDirectorySize(dir)
                totalFiles += countFiles(dir)
            }
        }

        // Check config directory
        if (service.configDir.isNotBlank()) {
            val dir = File(service.configDir)
            if (dir.exists()) {
                totalStorage += getDirectorySize(dir)
                totalFiles += countFiles(dir)
            }
        }

        // Check volumes
        for (vol in service.volumes) {
            val dir = File(vol.hostPath)
            if (dir.exists()) {
                totalStorage += getDirectorySize(dir)
                totalFiles += countFiles(dir)
            }
        }

        return totalStorage to totalFiles
    }

    private fun getDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return try {
            dir.walk().filter { it.isFile }.sumOf { it.length() }
        } catch (e: Exception) {
            0L
        }
    }

    private fun countFiles(dir: File): Int {
        if (!dir.exists()) return 0
        return try {
            dir.walk().filter { it.isFile }.count()
        } catch (e: Exception) {
            0
        }
    }

    /** Cleanup old snapshots and violations. */
    private fun cleanupOldData() {
        // Clean snapshots
        for ((_, list) in snapshots) {
            if (list.size > MAX_SNAPSHOTS_PER_SERVICE) {
                list.removeRange(0, list.size - MAX_SNAPSHOTS_PER_SERVICE)
            }
        }
        // Clean violations
        for ((_, list) in violations) {
            if (list.size > MAX_VIOLATIONS_HISTORY) {
                list.removeRange(0, list.size - MAX_VIOLATIONS_HISTORY)
            }
        }
    }

    /** Load policies from file. */
    private fun loadPolicies() {
        if (!File(ctx.getFilesDir, "resource-policies.json").exists()) {
            // Set default policies for core services
            setDefaultPolicies()
            return
        }
        try {
            val json = org.json.JSONObject(File(ctx.getFilesDir, "resource-policies.json").readText())
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val policy = ResourcePolicy.fromJson(json.getJSONObject(key))
                policies[key] = policy
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load policies: ${e.message}")
            setDefaultPolicies()
        }
    }

    private fun setDefaultPolicies() {
        // Core services get system default
        val coreServices = listOf("ssh", "web", "tunnel", "tailscale", "camera", "ai", "wol", "solver", "repeater", "network")
        for (id in coreServices) {
            policies[id] = ResourcePolicy.systemDefault()
        }
        savePolicies()
    }

    /** Save policies to file. */
    private fun savePolicies() {
        try {
            val json = org.json.JSONObject()
            for ((k, v) in policies) {
                json.put(k, v.toJson())
            }
            File(ctx.getFilesDir, "resource-policies.json").writeText(json.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save policies: ${e.message}")
        }
    }

    private fun loadViolations() {
        val file = File(ctx.getFilesDir, "resource-violations.json")
        if (!file.exists()) return
        try {
            val json = org.json.JSONObject(file.readText())
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val arr = json.getJSONArray(key)
                val list = mutableListOf<ResourceViolation>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    list.add(ResourceViolation(
                        serviceId = obj.getString("serviceId"),
                        type = ResourcePolicy.ViolationType.valueOf(obj.getString("type")),
                        currentValue = obj.getDouble("currentValue"),
                        threshold = obj.getDouble("threshold"),
                        timestamp = obj.getLong("timestamp"),
                        count = obj.getInt("count")
                    ))
                }
                violations[key] = list
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load violations: ${e.message}")
        }
    }

    private fun saveViolations() {
        try {
            val json = org.json.JSONObject()
            for ((k, v) in violations) {
                json.put(k, v.map { it.toJson() })
            }
            File(ctx.getFilesDir, "resource-violations.json").writeText(json.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save violations: ${e.message}")
        }
    }

    private fun saveSnapshots() {
        try {
            val json = org.json.JSONObject()
            for ((k, v) in snapshots) {
                json.put(k, v.map { it.toJson() })
            }
            File(ctx.getFilesDir, "resource-snapshots.json").writeText(json.toString(2))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save snapshots: ${e.message}")
        }
    }
}

/** Battery information. */
data class BatteryInfo(
    val level: Int,
    val charging: Boolean,
    val temperature: Double,
    val health: Int,
    val plugged: Int,
    val voltage: Int,
    val current: Int
)