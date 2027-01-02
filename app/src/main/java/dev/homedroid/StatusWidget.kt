package dev.homedroid

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import kotlin.math.roundToInt

/** What the home-screen widgets show, worked out apart from Android so it can be tested. */
object WidgetModel {
    /** One line: a coloured dot, a name, and a detail on the right. */
    data class Row(val name: String, val detail: String, val color: Int)

    // Mid-tones that read on both the light and the dark widget surface.
    const val OK = 0xFF34C27A.toInt()
    const val WARN = 0xFFF2A93B.toInt()
    const val BAD = 0xFFEF5350.toInt()
    const val OFF = 0xFF8A92A3.toInt()

    /** A phone: online with battery and temperature, or offline. */
    fun phone(name: String, online: Boolean, battery: Int, tempC: Double?, charging: Boolean): Row = if (!online) Row(name, "offline", BAD)
        else Row(name, "$battery%${if (charging) "⚡" else ""}${tempC?.let { " · %.0f °C".format(it) }.orEmpty()}",
            if ((tempC ?: 0.0) >= 45 || battery in 0..15 && !charging) WARN else OK)

    /** A service: crashing ones first, then starting, then running, each group by name. */
    fun services(daemons: List<Triple<String, String, Int>>): List<Row> = daemons
        .map { (label, state, restarts) ->
            val color = when (state) { "running" -> if (restarts > 0) WARN else OK; "starting" -> WARN; "backoff" -> BAD; else -> OFF }
            Row(label, when (state) { "backoff" -> "crashing"; "running" -> if (restarts > 0) "running · $restarts restarts" else "running"; else -> state }, color)
        }
        .sortedWith(compareBy({ listOf(BAD, WARN, OK, OFF).indexOf(it.color) }, { it.name.lowercase() }))

    /** A readable name for a supervised process (sshd, jellyfin, immich-server, deploy-blog…). */
    fun label(name: String, apps: List<AppDef>, deploys: List<Deploy>): String {
        CORE[name]?.let { return it }
        if (name.startsWith("deploy-")) deploys.firstOrNull { it.service == name }?.let { return it.name }
        for (a in apps) {
            if (a.services.isEmpty() && name == a.id) return a.name
            a.services.firstOrNull { "${a.id}-${it.name}" == name }?.let { return "${a.name} · ${it.name}" }
        }
        return name
    }

    /**
     * How many rows fit: phones first (at most 4), services in the rest; anything left over
     * becomes a "+N more" line. [rows] is the widget's height in rows.
     */
    fun fit(phones: List<Row>, services: List<Row>, rows: Int): Pair<List<Row>, List<Row>> {
        val p = phones.take(minOf(4, maxOf(1, rows / 2)))
        val room = maxOf(0, rows - p.size)
        val s = when {
            services.size <= room -> services
            room == 0 -> emptyList()
            else -> services.take(room - 1) + Row("+${services.size - room + 1} more", "", OFF)
        }
        return p to s
    }

    /** The status pill: Online, Needs attention, Starting or Stopped. */
    data class Status(val label: String, val color: Int)

    fun status(running: Boolean, active: Boolean, services: List<Row>): Status = when {
        running && services.any { it.color == BAD } -> Status("Needs attention", BAD)
        running -> Status("Online", OK)
        active -> Status("Starting", WARN)
        else -> Status("Stopped", OFF)
    }

    /** The line under the metrics, e.g. "5 of 6 services running". */
    fun summary(running: Boolean, services: List<Row>): String {
        if (!running) return "Server stopped"
        if (services.isEmpty()) return "No services turned on"
        val up = services.count { it.detail.startsWith("running") }
        return if (up == services.size) "All ${services.size} service${if (services.size == 1) "" else "s"} running"
            else "$up of ${services.size} services running"
    }

    /** Big-number formatting: "84%", "31°", "—" when unknown. */
    fun percent(v: Int): String = if (v < 0) "—" else "$v%"
    fun percent(v: Double?): String = if (v == null || v.isNaN() || v < 0) "—" else "${v.roundToInt()}%"
    fun degrees(c: Double?): String = if (c == null || c.isNaN() || c <= 0) "—" else "${c.roundToInt()}°"
    fun ramUsed(freeMb: Long, totalMb: Long): Int = if (totalMb <= 0) -1 else ((totalMb - freeMb).coerceAtLeast(0) * 100 / totalMb).toInt()

    /** The caption under the battery figure. */
    fun batteryLabel(percent: Int, charging: Boolean): String = when {
        charging && percent >= 100 -> "Full"
        charging -> "Charging"
        else -> "Battery"
    }

    /** The clock widget's status line: "Online · 84% charging". */
    fun clockLine(status: Status, battery: Int, charging: Boolean): String =
        status.label + if (battery < 0) "" else " · $battery%" + if (charging) " charging" else ""

    /**
     * The layouts, smallest first, with the least size (dp) each needs. Android 12+ gets them all
     * as a size map; older versions pick one with [size].
     * Small: status and battery. Compact: + header and metrics. Medium: + summary and action.
     * Large: + metrics strip, service rows and two buttons (~215 dp before any row).
     */
    enum class Size(val minWidth: Int, val minHeight: Int) { SMALL(0, 0), COMPACT(180, 90), MEDIUM(180, 140), LARGE(250, 250) }

    fun size(widthDp: Int, heightDp: Int): Size = Size.entries.last { widthDp >= it.minWidth && heightDp >= it.minHeight }

    /** Service rows that fit a large widget [heightDp] tall. */
    fun largeRows(heightDp: Int): Int = maxOf(1, (heightDp - 215) / 26)

    /** The Dock clock widget: a one-line strip below 180×110 dp, the stacked clock above. */
    fun clockFull(widthDp: Int, heightDp: Int): Boolean = widthDp >= 180 && heightDp >= 110

    private val CORE = mapOf("sshd" to "SSH & SFTP", "caddy" to "Web hosting", "cloudflared" to "Cloudflare Tunnel",
        "tailscaled" to "Tailscale", Ai.SERVICE to "AI model")
}

/** SharedPreferences backing default and per-instance widget customization. */
object WidgetPrefs {
    private const val NAME = "widget_prefs"
    private const val DEFAULT_KEY = "default"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private fun key(id: Int) = "widget_$id"

    fun loadDefault(ctx: Context): WidgetCore.Config =
        WidgetCore.Config.parse(prefs(ctx).getString(DEFAULT_KEY, null))

    fun load(ctx: Context, appWidgetId: Int): WidgetCore.Config {
        val p = prefs(ctx)
        val raw = p.getString(key(appWidgetId), null) ?: p.getString(DEFAULT_KEY, null)
        return WidgetCore.Config.parse(raw)
    }

    fun saveDefault(ctx: Context, config: WidgetCore.Config) =
        prefs(ctx).edit().putString(DEFAULT_KEY, config.toJson()).apply()

    fun save(ctx: Context, appWidgetId: Int, config: WidgetCore.Config) =
        prefs(ctx).edit().putString(key(appWidgetId), config.toJson()).apply()

    fun delete(ctx: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val editor = prefs(ctx).edit()
        for (id in appWidgetIds) editor.remove(key(id))
        editor.apply()
    }

    fun restore(ctx: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        if (oldWidgetIds.isEmpty() || newWidgetIds.isEmpty()) return
        val p = prefs(ctx)
        val existing = buildMap {
            for (id in oldWidgetIds) {
                if (id > 0) p.getString(key(id), null)?.let { put(id, it) }
            }
            for (id in newWidgetIds) {
                if (id > 0) p.getString(key(id), null)?.let { put(id, it) }
            }
        }
        val plan = WidgetCore.planRestore(existing, oldWidgetIds, newWidgetIds)
        if (plan.toWrite.isEmpty() && plan.toDelete.isEmpty()) return
        val editor = p.edit()
        for (id in plan.toDelete) editor.remove(key(id))
        for ((id, raw) in plan.toWrite) editor.putString(key(id), raw)
        editor.apply()
    }
}

/**
 * The home-screen widget: this phone's status pill, key metrics, services (and other cluster
 * phones), and an action. Three layouts: 2×1, 4×2 and 4×3+; Android 12+ picks between them
 * as the widget is resized. The server refreshes it every minute (see [ServerService]).
 */
class StatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refreshAsync(this, context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        refreshAsync(this, context, overriddenId = id, overriddenOptions = options)

    override fun onDeleted(context: Context, appWidgetIds: IntArray) = WidgetPrefs.delete(context, appWidgetIds)

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        WidgetPrefs.restore(context, oldWidgetIds, newWidgetIds)
        refreshAsync(this, context)
    }

    /** Everything both widgets show, gathered once per refresh. */
    internal class Data(ctx: Context) {
        val running = ServerService.running
        val dev = Device(ctx)
        val metrics = runCatching { Metrics.sample(ctx) }.getOrNull()
        val phones = mutableListOf<WidgetModel.Row>()
        val services: List<WidgetModel.Row>
        val status: WidgetModel.Status
        val snapshot: WidgetCore.Snapshot
        val url: String?
        val name: String

        init {
            val cluster = Cluster.instance
            name = cluster?.name ?: Build.MODEL
            val members = if (running && cluster != null) try { cluster.membersJson() } catch (_: Exception) { JSONArray() } else JSONArray()
            for (i in 0 until members.length()) {
                val m = members.getJSONObject(i)
                val s = m.optJSONObject("status")
                val temp = s?.optJSONObject("metrics")?.optDouble("cpuTemp")?.takeIf { !it.isNaN() } ?: s?.optDouble("batteryTemp")
                phones += WidgetModel.phone(m.optString("name"), m.optBoolean("online"), s?.optInt("battery") ?: -1, temp, s?.optBoolean("charging") == true)
            }
            val paths = Paths(ctx)
            val apps = Apps(ctx, paths).catalog
            val deploys = try { Deploys(ctx, paths).all() } catch (_: Exception) { emptyList() }
            val daemons = ServerService.supervisor?.daemons.orEmpty()
            services = WidgetModel.services(daemons
                .map { Triple(WidgetModel.label(it.spec.name, apps, deploys), it.state.name.lowercase(), it.restarts) })
            status = WidgetModel.status(running, ServerService.active, services)
            val cpuTemp = metrics?.optDouble("cpuTemp")?.takeIf { !it.isNaN() }
            val cpu = metrics?.optDouble("cpu")?.takeIf { !it.isNaN() }
            snapshot = WidgetCore.Snapshot(
                running = running,
                batteryPercent = dev.batteryPercent,
                charging = dev.charging,
                tempC = cpuTemp ?: dev.batteryTempC.toDouble(),
                cpuPercent = cpu,
                ramFreeMb = dev.ramFreeMb,
                ramTotalMb = dev.ramTotalMb,
                storageFreeMb = dev.storageFreeMb,
                storageTotalMb = dev.storageTotalMb,
                serverUptimeS = WidgetCore.serverUptimeSeconds(running, ServerService.startedAtMs, SystemClock.elapsedRealtime()),
                phoneUptimeS = dev.uptimeS,
                attentionCount = services.count { it.color == WidgetModel.BAD || it.color == WidgetModel.WARN },
                totalRestarts = daemons.sumOf { it.restarts },
            )
            url = dev.ips.firstOrNull()?.let { "http://$it:${Config(ctx).dashboardPort}" }
        }
    }

    companion object {
        private val MEDIUM_SLOTS = listOf(
            Triple(R.id.m_slot_1, R.id.m_battery, R.id.m_battery_label),
            Triple(R.id.m_slot_2, R.id.m_temp, R.id.m_temp_label),
            Triple(R.id.m_slot_3, R.id.m_cpu, R.id.m_cpu_label),
        )
        private val LARGE_SLOTS = MEDIUM_SLOTS + Triple(R.id.m_slot_4, R.id.m_ram, R.id.m_ram_label)

        fun ids(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, StatusWidget::class.java))

        internal fun sample(ctx: Context): Data = Data(ctx.applicationContext)

        internal fun preview(ctx: Context, d: Data, config: WidgetCore.Config, size: WidgetModel.Size): RemoteViews =
            layout(ctx, d, config, size, rows = 4)

        internal fun refreshAsync(
            receiver: AppWidgetProvider,
            context: Context,
            overriddenId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
            overriddenOptions: Bundle? = null,
        ) {
            val pending = receiver.goAsync()
            Thread({
                try {
                    refresh(context, overriddenId = overriddenId, overriddenOptions = overriddenOptions)
                } finally {
                    pending.finish()
                }
            }, "widget").start()
        }

        /**
         * Redraws every placed status and Dock clock widget (plus optional [extraId] when a newly
         * placed launcher widget is saved before [AppWidgetManager.getAppWidgetIds] lists it);
         * does nothing (and asks no phones) when none is placed. Slow: not on the main thread.
         */
        fun refresh(
            context: Context,
            extraId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
            overriddenId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
            overriddenOptions: Bundle? = null,
        ) {
            val ctx = context.applicationContext
            val ids = buildSet {
                addAll(ids(ctx).toList())
                if (extraId != AppWidgetManager.INVALID_APPWIDGET_ID) add(extraId)
            }
            val clockIds = DockClockWidget.ids(ctx)
            if (ids.isEmpty() && clockIds.isEmpty()) return
            val manager = AppWidgetManager.getInstance(ctx)
            val d = Data(ctx)
            for (id in ids) {
                val config = WidgetPrefs.load(ctx, id)
                val showMetrics = config.metrics.isNotEmpty()
                val options = if (id == overriddenId && overriddenOptions != null) overriddenOptions else manager.getAppWidgetOptions(id)
                val views = if (Build.VERSION.SDK_INT >= 31) {
                    val rows = WidgetCore.largeRows(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 300), showMetrics, config.showActions)
                    RemoteViews(WidgetModel.Size.entries.associate { SizeF(it.minWidth.toFloat(), it.minHeight.toFloat()) to layout(ctx, d, config, it, rows) })
                } else {
                    // Before Android 12: portrait uses min width × max height, landscape max width × min height.
                    val (land, port) = orientations(options)
                    RemoteViews(
                        layout(ctx, d, config, WidgetModel.size(land.first, land.second), WidgetCore.largeRows(land.second, showMetrics, config.showActions)),
                        layout(ctx, d, config, WidgetModel.size(port.first, port.second), WidgetCore.largeRows(port.second, showMetrics, config.showActions)),
                    )
                }
                manager.updateAppWidget(id, views)
            }
            for (id in clockIds) manager.updateAppWidget(id, DockClockWidget.views(ctx, manager.getAppWidgetOptions(id), d.status, d.dev.batteryPercent, d.dev.charging))
        }

        /** (width, height) in landscape and in portrait, from the widget's options. */
        internal fun orientations(o: Bundle): Pair<Pair<Int, Int>, Pair<Int, Int>> {
            val minW = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            val maxW = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, minW)
            val minH = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
            val maxH = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minH)
            return (maxW to minH) to (minW to maxH)
        }

        private fun layout(ctx: Context, d: Data, config: WidgetCore.Config, size: WidgetModel.Size, rows: Int) = when (size) {
            WidgetModel.Size.SMALL -> small(ctx, d, config)
            WidgetModel.Size.COMPACT -> medium(ctx, d, config, R.layout.widget_status_compact)
            WidgetModel.Size.MEDIUM -> medium(ctx, d, config, R.layout.widget_status)
            WidgetModel.Size.LARGE -> large(ctx, d, config, rows)
        }

        private fun pill(v: RemoteViews, s: WidgetModel.Status) {
            v.setTextViewText(R.id.status_label, s.label)
            v.setInt(R.id.status_dot, "setColorFilter", s.color)
        }

        private fun appIntent(ctx: Context) =
            PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

        /** Running: open the dashboard in the browser. Stopped: start the server. */
        private fun action(ctx: Context, v: RemoteViews, d: Data) {
            val running = d.running && d.url != null
            v.setTextViewText(R.id.widget_action, if (d.running) "Dashboard" else if (ServerService.active) "Starting…" else "Start server")
            val intent = when {
                running -> PendingIntent.getActivity(ctx, 1, Intent(Intent.ACTION_VIEW, Uri.parse(d.url)), PendingIntent.FLAG_IMMUTABLE)
                d.running -> appIntent(ctx)
                else -> PendingIntent.getForegroundService(ctx, 2, Intent(ctx, ServerService::class.java), PendingIntent.FLAG_IMMUTABLE)
            }
            v.setOnClickPendingIntent(R.id.widget_action, intent)
        }

        private fun applyTileColor(ctx: Context, v: RemoteViews, valueId: Int, color: Int?) {
            // Explicitly reset cleared alert colors so launcher reapply() drops stale tints while keeping API 31+ day/night colors dynamic.
            when {
                color != null -> v.setTextColor(valueId, color)
                Build.VERSION.SDK_INT >= 31 -> v.setColor(valueId, "setTextColor", R.color.widget_on_surface)
                else -> v.setTextColor(valueId, ctx.getColor(R.color.widget_on_surface))
            }
        }

        private fun applyMetrics(
            ctx: Context,
            v: RemoteViews,
            d: Data,
            config: WidgetCore.Config,
            slots: List<Triple<Int, Int, Int>>,
            hideStripWhenEmpty: Boolean,
        ) {
            val tiles = WidgetCore.tiles(d.snapshot, config.metrics, slots.size)
            v.setViewVisibility(R.id.widget_metrics, if (hideStripWhenEmpty && tiles.isEmpty()) View.GONE else View.VISIBLE)
            slots.forEachIndexed { i, (slotId, valueId, labelId) ->
                val tile = tiles.getOrNull(i)
                v.setViewVisibility(slotId, if (tile == null) View.GONE else View.VISIBLE)
                if (tile != null) {
                    v.setTextViewText(valueId, tile.value)
                    v.setTextViewText(labelId, tile.label)
                    applyTileColor(ctx, v, valueId, tile.color)
                }
            }
        }

        private fun small(ctx: Context, d: Data, config: WidgetCore.Config) = RemoteViews(ctx.packageName, R.layout.widget_status_small).apply {
            pill(this, d.status)
            setTextViewText(R.id.widget_name, d.name)
            val tile = WidgetCore.smallTile(d.snapshot, config.metrics)
            setViewVisibility(R.id.m_slot_1, if (tile == null) View.GONE else View.VISIBLE)
            if (tile != null) {
                setTextViewText(R.id.m_battery, tile.value)
                setTextViewText(R.id.m_battery_label, tile.label)
                applyTileColor(ctx, this, R.id.m_battery, tile.color)
            }
            setOnClickPendingIntent(android.R.id.background, appIntent(ctx))
        }

        private fun medium(ctx: Context, d: Data, config: WidgetCore.Config, layout: Int) = RemoteViews(ctx.packageName, layout).apply {
            pill(this, d.status)
            setTextViewText(R.id.widget_name, d.name)
            // Keep the weighted metrics strip present when empty so the footer stays pinned to the bottom.
            applyMetrics(ctx, this, d, config, MEDIUM_SLOTS, hideStripWhenEmpty = false)
            if (layout == R.layout.widget_status) {
                val summary = WidgetCore.mediumSummary(d.running, d.services, config.services)
                if (summary == null && !config.showActions) {
                    setViewVisibility(R.id.widget_footer, View.GONE)
                } else {
                    setViewVisibility(R.id.widget_footer, View.VISIBLE)
                    setViewVisibility(R.id.widget_summary, if (summary == null) View.INVISIBLE else View.VISIBLE)
                    if (summary != null) setTextViewText(R.id.widget_summary, summary)
                    setViewVisibility(R.id.widget_action, if (config.showActions) View.VISIBLE else View.GONE)
                    if (config.showActions) action(ctx, this, d)
                }
            }
            setOnClickPendingIntent(android.R.id.background, appIntent(ctx))
        }

        private fun large(ctx: Context, d: Data, config: WidgetCore.Config, rows: Int) = RemoteViews(ctx.packageName, R.layout.widget_status_large).apply {
            pill(this, d.status)
            setTextViewText(R.id.widget_name, d.name)
            applyMetrics(ctx, this, d, config, LARGE_SLOTS, hideStripWhenEmpty = true)
            // Other cluster phones get rows too; this phone is already the header.
            val others = d.phones.filter { it.name != d.name }
            val showServices = config.services != WidgetCore.ServicesMode.NONE
            val filteredPhones = if (showServices) WidgetCore.filterServices(others, config.services) else emptyList()
            val filtered = if (showServices) WidgetCore.filterServices(d.services, config.services) else emptyList()
            val (p, s) = if (showServices) WidgetModel.fit(filteredPhones, filtered, rows) else emptyList<WidgetModel.Row>() to emptyList()
            removeAllViews(R.id.widget_services)
            (p + s).forEach { addView(R.id.widget_services, row(ctx, it)) }
            val emptyMsg = if (p.isEmpty() && filtered.isEmpty()) WidgetCore.largeEmptyMessage(d.running, config.services, d.services.size) else null
            setTextViewText(R.id.widget_services_label, WidgetCore.largeSectionTitle(config.services, p.isNotEmpty()))
            setViewVisibility(R.id.widget_services_label, if (!showServices || (p.isEmpty() && emptyMsg != null)) View.GONE else View.VISIBLE)
            setViewVisibility(R.id.widget_message, if (emptyMsg != null) View.VISIBLE else View.GONE)
            if (emptyMsg != null) setTextViewText(R.id.widget_message, emptyMsg)
            setViewVisibility(R.id.widget_actions, if (config.showActions) View.VISIBLE else View.GONE)
            if (config.showActions) {
                action(ctx, this, d)
                setOnClickPendingIntent(R.id.widget_dock, DockClockWidget.dockIntent(ctx))
            }
            setOnClickPendingIntent(android.R.id.background, appIntent(ctx))
        }

        private fun row(ctx: Context, r: WidgetModel.Row) = RemoteViews(ctx.packageName, R.layout.widget_row).apply {
            setTextViewText(R.id.row_name, r.name)
            setTextViewText(R.id.row_detail, r.detail)
            setInt(R.id.row_dot, "setColorFilter", r.color)
        }
    }
}

/** A mini Dock clock for the home screen: TextClock ticks on its own; the status line comes from [StatusWidget.refresh]. */
class DockClockWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = StatusWidget.refreshAsync(this, context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = StatusWidget.refreshAsync(this, context)

    companion object {
        fun ids(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, DockClockWidget::class.java))

        fun dockIntent(ctx: Context): PendingIntent =
            PendingIntent.getActivity(ctx, 3, DockActivity.intent(ctx, false), PendingIntent.FLAG_IMMUTABLE)

        internal fun views(ctx: Context, options: Bundle, status: WidgetModel.Status, battery: Int, charging: Boolean): RemoteViews {
            fun build(layout: Int) = RemoteViews(ctx.packageName, layout).apply {
                setTextViewText(R.id.clock_status, WidgetModel.clockLine(status, battery, charging))
                setInt(R.id.status_dot, "setColorFilter", status.color)
                setOnClickPendingIntent(android.R.id.background, dockIntent(ctx))
            }
            fun pick(size: Pair<Int, Int>) = build(if (WidgetModel.clockFull(size.first, size.second)) R.layout.widget_clock else R.layout.widget_clock_small)
            if (Build.VERSION.SDK_INT >= 31) return RemoteViews(mapOf(
                SizeF(0f, 0f) to build(R.layout.widget_clock_small),
                SizeF(180f, 110f) to build(R.layout.widget_clock),
            ))
            val (land, port) = StatusWidget.orientations(options)
            return RemoteViews(pick(land), pick(port))
        }
    }
}
