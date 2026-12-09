package dev.homedroid

import java.io.File

/** A daemon to supervise: its argv, extra environment and, if not the home folder, its working directory. */
data class Spec(
    val name: String,
    val command: List<String>,
    val env: Map<String, String> = emptyMap(),
    val workdir: File? = null,
)

/**
 * Pure diff and grouping logic for [Supervisor], kept Android-free for direct JVM tests.
 */
object SupervisorCore {
    data class ReconcilePlan(
        val toStop: List<String>,
        val toStart: List<Spec>,
        val unchanged: List<String>,
    ) {
        val isEmpty: Boolean get() = toStop.isEmpty() && toStart.isEmpty()
    }

    data class AppGroupInfo(
        val id: String,
        val serviceNames: List<String>,
        val updateKind: String,
    )

    data class RestartGroup(
        val appIds: List<String>,
        val serviceNames: List<String>,
    )

    /**
     * Computes which running daemons must stop, which desired daemons must start, and which stay
     * untouched. Preserves [desired] insertion order (last entry wins for duplicate names).
     */
    fun plan(
        running: List<Spec>,
        desired: List<Spec>,
        forceRestart: Set<String> = emptySet(),
    ): ReconcilePlan {
        val desiredByName = LinkedHashMap<String, Spec>()
        for (spec in desired) desiredByName[spec.name] = spec

        val runningByName = LinkedHashMap<String, Spec>()
        for (spec in running) runningByName[spec.name] = spec

        val toStop = mutableListOf<String>()
        val unchanged = mutableListOf<String>()
        for ((name, current) in runningByName) {
            val target = desiredByName[name]
            if (target == null || target != current || name in forceRestart) {
                toStop += name
            } else {
                unchanged += name
            }
        }

        val stopSet = toStop.toSet()
        val toStart = mutableListOf<Spec>()
        for (spec in desiredByName.values) {
            if (spec.name !in runningByName || spec.name in stopSet) {
                toStart += spec
            }
        }

        return ReconcilePlan(toStop, toStart, unchanged)
    }

    /**
     * Resolves the group of installed apps (and their supervised daemon names) whose services must
     * stop and restart for a single or batch update. When [apkUpgraded] is true, every installed
     * `apk`-based module joins the group because `apk upgrade` upgrades their primary packages/assets
     * on disk and updates their status in [AppUpdates], while non-`apk` Alpine-hosted services are
     * intentionally left running.
     */
    fun updateRestartGroup(
        installedApps: List<AppGroupInfo>,
        targetAppIds: Set<String>,
        apkUpgraded: Boolean,
    ): RestartGroup {
        if (targetAppIds.isEmpty()) return RestartGroup(emptyList(), emptyList())
        val affected = installedApps.filter { app ->
            app.id in targetAppIds || (apkUpgraded && app.updateKind == "apk")
        }
        return RestartGroup(
            appIds = affected.map { it.id }.distinct(),
            serviceNames = affected.flatMap { it.serviceNames }.distinct(),
        )
    }

    /**
     * Aggregates a module's daemon states from [Supervisor.daemons].
     *
     * Returns `"stopped"` only when every daemon has been removed from [Supervisor.daemons] (after
     * [Supervisor.halt] finishes). While any tracked daemon is shutting down (`"stopped"`, only
     * reached on stop) or partially absent alongside live siblings, returns `"stopping"` so callers
     * such as cluster export wait for process exit before reading data files.
     */
    fun aggregateAppState(states: List<String?>): String {
        if (states.isEmpty() || states.all { it == null }) return "stopped"
        if (states.any { it == "stopped" || it == null }) return "stopping"
        if (states.any { it == "backoff" }) return "backoff"
        if (states.any { it == "starting" }) return "starting"
        return "running"
    }
}
