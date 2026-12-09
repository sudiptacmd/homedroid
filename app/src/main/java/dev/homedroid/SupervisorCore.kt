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
     * stop/restart for a batch update. When [apkUpgraded] is true, every installed `apk`-based
     * module joins the group so none keep running against upgraded shared Alpine libraries.
     */
    fun updateRestartGroup(
        installedApps: List<AppGroupInfo>,
        targetAppIds: Set<String>,
        apkUpgraded: Boolean,
    ): RestartGroup {
        val affected = installedApps.filter { app ->
            app.id in targetAppIds || (apkUpgraded && app.updateKind == "apk")
        }
        return RestartGroup(
            appIds = affected.map { it.id }.distinct(),
            serviceNames = affected.flatMap { it.serviceNames }.distinct(),
        )
    }
}
