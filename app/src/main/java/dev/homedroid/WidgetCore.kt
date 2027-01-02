package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure configuration, filtering, and formatting logic for the home-screen status widget.
 * Kept free of Android imports so it can be exercised directly by JVM unit tests.
 */
object WidgetCore {
    const val MAX_METRICS = 4

    enum class Metric(val id: String) {
        BATTERY("battery"),
        TEMP("temp"),
        CPU("cpu"),
        RAM("ram"),
        STORAGE("storage"),
        SERVER_UPTIME("server_uptime"),
        PHONE_UPTIME("phone_uptime"),
        ATTENTION("attention"),
        RESTARTS("restarts");

        companion object {
            fun byId(id: String): Metric? = entries.firstOrNull { it.id == id }
        }
    }

    enum class ServicesMode(val id: String) {
        ALL("all"),
        ATTENTION("attention"),
        NONE("none");

        companion object {
            fun byId(id: String): ServicesMode = entries.firstOrNull { it.id == id } ?: ALL
        }
    }

    val DEFAULT_METRICS: List<Metric> = listOf(Metric.BATTERY, Metric.TEMP, Metric.CPU, Metric.RAM)

    data class Config(
        val metrics: List<Metric> = DEFAULT_METRICS,
        val services: ServicesMode = ServicesMode.ALL,
        val showActions: Boolean = true,
    ) {
        /** Adds or removes [metric]. Adding beyond [MAX_METRICS] is ignored and returns `this`. */
        fun toggle(metric: Metric): Config {
            if (metric in metrics) return copy(metrics = metrics - metric)
            if (metrics.size >= MAX_METRICS) return this
            return copy(metrics = metrics + metric)
        }

        /** Moves [metric] by [delta] slots (-1 up, +1 down), clamped inside [metrics]. */
        fun move(metric: Metric, delta: Int): Config {
            val idx = metrics.indexOf(metric)
            if (idx < 0) return this
            val target = (idx + delta).coerceIn(0, metrics.lastIndex)
            if (target == idx) return this
            val next = metrics.toMutableList()
            next.removeAt(idx)
            next.add(target, metric)
            return copy(metrics = next)
        }

        fun toJson(): String = JSONObject().apply {
            put("metrics", JSONArray(metrics.map { it.id }))
            put("services", services.id)
            put("showActions", showActions)
        }.toString()

        companion object {
            val DEFAULT = Config()

            /**
             * Parses stored widget config JSON. An explicit empty `"metrics": []` array is kept
             * so users can hide all metrics; missing/non-array `"metrics"` or malformed JSON falls
             * back to [DEFAULT].
             */
            fun parse(raw: String?): Config {
                if (raw.isNullOrBlank()) return DEFAULT
                val obj = try {
                    JSONObject(raw)
                } catch (_: Exception) {
                    return DEFAULT
                }
                val arr = obj.optJSONArray("metrics") ?: return DEFAULT
                val parsed = mutableListOf<Metric>()
                for (i in 0 until arr.length()) {
                    val m = Metric.byId(arr.optString(i)) ?: continue
                    if (m !in parsed) parsed += m
                    if (parsed.size >= MAX_METRICS) break
                }
                val mode = ServicesMode.byId(obj.optString("services", ServicesMode.ALL.id))
                val actions = obj.optBoolean("showActions", true)
                return Config(metrics = parsed, services = mode, showActions = actions)
            }
        }
    }

    data class Snapshot(
        val running: Boolean,
        val batteryPercent: Int,
        val charging: Boolean,
        val tempC: Double?,
        val cpuPercent: Double?,
        val ramFreeMb: Long,
        val ramTotalMb: Long,
        val storageFreeMb: Long,
        val storageTotalMb: Long,
        val serverUptimeS: Long,
        val phoneUptimeS: Long,
        val attentionCount: Int,
        val totalRestarts: Int,
    )

    /** A single rendered metric cell. A null [color] keeps the XML dynamic theme text color. */
    data class Tile(val value: String, val label: String, val color: Int? = null)

    fun serverUptimeSeconds(running: Boolean, startedAtMs: Long, nowMs: Long): Long {
        if (!running || startedAtMs <= 0L || nowMs < startedAtMs) return -1L
        return (nowMs - startedAtMs) / 1000L
    }

    fun formatUptime(seconds: Long): String {
        if (seconds < 0L) return "—"
        val totalMin = seconds / 60L
        if (totalMin < 1L) return "<1m"
        val days = totalMin / (24L * 60L)
        val hours = (totalMin / 60L) % 24L
        val mins = totalMin % 60L
        return when {
            days > 0L -> "${days}d ${hours}h"
            hours > 0L -> "${hours}h ${mins}m"
            else -> "${mins}m"
        }
    }

    fun formatStorage(freeMb: Long, totalMb: Long): String {
        if (totalMb <= 0L || freeMb < 0L) return "—"
        val gb = freeMb / 1024.0
        return when {
            gb >= 1024.0 -> String.format(Locale.US, "%.1f TB", gb / 1024.0)
            gb >= 10.0 -> "${gb.roundToInt()} GB"
            gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
            else -> "$freeMb MB"
        }
    }

    fun tile(metric: Metric, s: Snapshot): Tile = when (metric) {
        Metric.BATTERY -> Tile(
            value = WidgetModel.percent(s.batteryPercent),
            label = WidgetModel.batteryLabel(s.batteryPercent, s.charging),
            color = if (s.batteryPercent in 0..15 && !s.charging) WidgetModel.WARN else null,
        )
        Metric.TEMP -> Tile(
            value = WidgetModel.degrees(s.tempC),
            label = "Temp",
            color = if ((s.tempC ?: 0.0) >= 45.0) WidgetModel.WARN else null,
        )
        Metric.CPU -> Tile(
            value = if (s.running) WidgetModel.percent(s.cpuPercent) else "—",
            label = "CPU",
        )
        Metric.RAM -> Tile(
            value = WidgetModel.percent(WidgetModel.ramUsed(s.ramFreeMb, s.ramTotalMb)),
            label = "Memory",
        )
        Metric.STORAGE -> Tile(
            value = formatStorage(s.storageFreeMb, s.storageTotalMb),
            label = "Free",
        )
        Metric.SERVER_UPTIME -> Tile(
            value = if (s.running) formatUptime(s.serverUptimeS) else "—",
            label = "Server up",
        )
        Metric.PHONE_UPTIME -> Tile(
            value = formatUptime(s.phoneUptimeS),
            label = "Phone up",
        )
        Metric.ATTENTION -> Tile(
            value = if (!s.running) "—" else s.attentionCount.toString(),
            label = "Attention",
            color = if (s.running && s.attentionCount > 0) WidgetModel.BAD else null,
        )
        Metric.RESTARTS -> Tile(
            value = if (!s.running) "—" else s.totalRestarts.toString(),
            label = "Restarts",
            color = if (s.running && s.totalRestarts > 0) WidgetModel.WARN else null,
        )
    }

    fun tiles(s: Snapshot, metrics: List<Metric>, maxSlots: Int): List<Tile> =
        metrics.take(maxOf(0, maxSlots)).map { tile(it, s) }

    /**
     * Compact 2x1 right-hand metric. Preserves the classic Battery + Temp pairing (with charging
     * bolt) when Battery is first and Temp is also selected; returns null when metrics are empty.
     */
    fun smallTile(s: Snapshot, metrics: List<Metric>): Tile? {
        if (metrics.isEmpty()) return null
        val first = metrics[0]
        if (first == Metric.BATTERY && Metric.TEMP in metrics) {
            val deg = WidgetModel.degrees(s.tempC)
            return Tile(
                value = WidgetModel.percent(s.batteryPercent),
                label = if (s.charging) "⚡ $deg" else deg,
                color = if (s.batteryPercent in 0..15 && !s.charging) WidgetModel.WARN else null,
            )
        }
        return tile(first, s)
    }

    fun filterServices(services: List<WidgetModel.Row>, mode: ServicesMode): List<WidgetModel.Row> = when (mode) {
        ServicesMode.ALL -> services
        ServicesMode.ATTENTION -> services.filter { it.color == WidgetModel.BAD || it.color == WidgetModel.WARN }
        ServicesMode.NONE -> emptyList()
    }

    fun largeSectionTitle(mode: ServicesMode, hasPhones: Boolean): String = when {
        mode == ServicesMode.ATTENTION && hasPhones -> "Cluster & issues"
        mode == ServicesMode.ATTENTION -> "Needs attention"
        hasPhones -> "Cluster & services"
        else -> "Services"
    }

    fun largeEmptyMessage(running: Boolean, mode: ServicesMode, totalServices: Int): String? {
        if (mode == ServicesMode.NONE) return null
        if (!running) return "The server is stopped. Start it to bring your apps online."
        if (totalServices == 0) return "Nothing is running yet. Turn on a module in the dashboard."
        if (mode == ServicesMode.ATTENTION) {
            return "All $totalServices service${if (totalServices == 1) "" else "s"} healthy."
        }
        return null
    }

    fun mediumSummary(running: Boolean, services: List<WidgetModel.Row>, mode: ServicesMode): String? {
        if (mode == ServicesMode.NONE) return null
        if (mode != ServicesMode.ATTENTION) return WidgetModel.summary(running, services)
        if (!running) return "Server stopped"
        if (services.isEmpty()) return "No services turned on"
        val issues = services.count { it.color == WidgetModel.BAD || it.color == WidgetModel.WARN }
        return if (issues == 0) {
            "All ${services.size} service${if (services.size == 1) "" else "s"} healthy"
        } else {
            "$issues of ${services.size} need attention"
        }
    }

    /** Row capacity for the large widget when optional sections are hidden. */
    fun largeRows(heightDp: Int, showMetrics: Boolean, showActions: Boolean): Int {
        val overhead = 215 - (if (showMetrics) 0 else 68) - (if (showActions) 0 else 44)
        return maxOf(1, (heightDp - overhead) / 26)
    }

    data class RestorePlan(
        val toWrite: Map<Int, String>,
        val toDelete: Set<Int>,
    )

    /**
     * Plans how saved per-widget preferences should be migrated during launcher restore.
     *
     * All reads come from the immutable [existing] snapshot before deciding writes and deletes so
     * overlapping chains (`[1, 2] -> [2, 3]`) and swaps (`[1, 2] -> [2, 1]`) never clobber each
     * other. Unconfigured old widgets clear any stale entry at their destination ID.
     */
    fun planRestore(existing: Map<Int, String>, oldIds: IntArray, newIds: IntArray): RestorePlan {
        val count = minOf(oldIds.size, newIds.size)
        val toWrite = linkedMapOf<Int, String>()
        val retained = mutableSetOf<Int>()
        val candidatesToDelete = linkedSetOf<Int>()

        for (i in 0 until count) {
            val oldId = oldIds[i]
            val newId = newIds[i]
            if (oldId <= 0 || newId <= 0) continue

            val raw = existing[oldId]
            if (raw != null) {
                if (oldId == newId) {
                    retained += newId
                } else {
                    toWrite[newId] = raw
                }
            } else if (newId in existing) {
                candidatesToDelete += newId
            }

            if (oldId in existing) {
                candidatesToDelete += oldId
            }
        }

        val toDelete = candidatesToDelete.filterTo(linkedSetOf()) { it !in toWrite && it !in retained }
        return RestorePlan(toWrite = toWrite, toDelete = toDelete)
    }
}
