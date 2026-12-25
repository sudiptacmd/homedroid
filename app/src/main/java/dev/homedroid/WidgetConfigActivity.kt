package dev.homedroid

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Configures the Homedroid status home-screen widget. Launched either from Settings (default
 * settings for widgets without their own override) or by the launcher when placing/reconfiguring
 * a specific widget instance ([AppWidgetManager.EXTRA_APPWIDGET_ID]).
 */
class WidgetConfigActivity : MobileActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private val isInstance get() = appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID

    private var draft = WidgetCore.Config.DEFAULT
    private var previewSize = WidgetModel.Size.LARGE
    private var sampleData: StatusWidget.Data? = null

    private lateinit var previewBox: PreviewFrame
    private lateinit var sizeToggle: MobileUi.Segmented
    private lateinit var metricsSupporting: TextView
    private lateinit var metricsGroup: MobileUi.GroupLayout
    private lateinit var servicesToggle: MobileUi.Segmented
    private lateinit var actionsSwitch: MobileUi.SwitchRow

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (isInstance) {
            setResult(RESULT_CANCELED, resultIntent())
        }

        draft = if (savedInstanceState != null) {
            WidgetCore.Config.parse(savedInstanceState.getString(STATE_DRAFT))
        } else if (isInstance) {
            WidgetPrefs.load(this, appWidgetId)
        } else {
            WidgetPrefs.loadDefault(this)
        }
        previewSize = savedInstanceState?.getString(STATE_PREVIEW_SIZE)
            ?.let { saved -> PREVIEW_SIZES.firstOrNull { it.name == saved } }
            ?: WidgetModel.Size.LARGE

        val subtitle = getString(
            if (isInstance) R.string.widget_config_subtitle_instance else R.string.widget_config_subtitle_default,
        )
        val page = design.page(
            selected = null,
            title = getString(R.string.widget_config_title),
            subtitle = subtitle,
            back = true,
        )
        design.topAction(Icon.Refresh, getString(R.string.widget_config_reset)) { resetToDefaults() }

        // Live preview section
        page.addView(design.header(getString(R.string.widget_config_preview)))
        val previewCard = design.card(CardKind.Filled, color = design.p.surfaceHigh, padding = Space.MD).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        previewBox = PreviewFrame(this).apply {
            maxWidthPx = design.dp(previewMaxWidthDp(previewSize))
        }
        previewCard.addView(
            previewBox,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, design.dp(previewHeightDp(previewSize))).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        sizeToggle = design.segmented(
            listOf(
                getString(R.string.widget_config_size_small),
                getString(R.string.widget_config_size_medium),
                getString(R.string.widget_config_size_large),
            ),
            selected = PREVIEW_SIZES.indexOf(previewSize).coerceAtLeast(0),
        ) { index ->
            previewSize = PREVIEW_SIZES[index]
            previewBox.maxWidthPx = design.dp(previewMaxWidthDp(previewSize))
            previewBox.layoutParams = (previewBox.layoutParams as LinearLayout.LayoutParams).apply {
                height = design.dp(previewHeightDp(previewSize))
            }
            previewBox.requestLayout()
            renderPreview()
        }
        previewCard.addView(sizeToggle.view, design.lp(top = Space.SM))
        page.addView(previewCard, design.lp(bottom = Space.XS))

        // Metrics section (active first in order, then inactive)
        val metricsHeader = design.header(
            getString(R.string.widget_config_metrics),
            getString(R.string.widget_config_metrics_body, draft.metrics.size),
        )
        metricsSupporting = metricsHeader.getChildAt(1) as TextView
        page.addView(metricsHeader)
        metricsGroup = design.group(page)
        rebuildMetrics()

        // Services list filter section
        val servicesGroup = design.group(
            page,
            getString(R.string.widget_config_services),
            getString(R.string.widget_config_services_body),
        )
        val modeEntries = listOf(
            WidgetCore.ServicesMode.ALL to R.string.widget_config_services_all,
            WidgetCore.ServicesMode.ATTENTION to R.string.widget_config_services_attention,
            WidgetCore.ServicesMode.NONE to R.string.widget_config_services_none,
        )
        servicesToggle = design.segmented(
            modeEntries.map { getString(it.second) },
            modeEntries.indexOfFirst { it.first == draft.services }.coerceAtLeast(0),
        ) { index ->
            draft = draft.copy(services = modeEntries[index].first)
            renderPreview()
        }
        servicesGroup.item(design.column().apply {
            setPadding(design.dp(Space.MD), design.dp(Space.SM), design.dp(Space.MD), design.dp(Space.SM))
            addView(servicesToggle.view)
        })

        // Controls section
        val controlsGroup = design.group(page, getString(R.string.widget_config_controls))
        actionsSwitch = design.switchRow(
            Icon.OpenExternal,
            getString(R.string.widget_config_actions),
            getString(R.string.widget_config_actions_body),
            draft.showActions,
        ) { on ->
            draft = draft.copy(showActions = on)
            renderPreview()
        }
        controlsGroup.item(actionsSwitch.view)

        // Save button
        val save = design.button(getString(R.string.common_save), ButtonKind.Filled, large = true) { saveAndClose() }
        page.addView(save, design.lp(top = Space.LG, bottom = Space.SM))
    }

    override fun onResumeUnlocked() {
        super.onResumeUnlocked()
        loadSampleAsync()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DRAFT, draft.toJson())
        outState.putString(STATE_PREVIEW_SIZE, previewSize.name)
    }

    private fun resultIntent() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    private fun previewHeightDp(size: WidgetModel.Size): Int = when (size) {
        WidgetModel.Size.SMALL -> PREVIEW_HEIGHT_SMALL_DP
        WidgetModel.Size.LARGE -> PREVIEW_HEIGHT_LARGE_DP
        else -> PREVIEW_HEIGHT_MEDIUM_DP
    }

    private fun previewMaxWidthDp(size: WidgetModel.Size): Int = when (size) {
        WidgetModel.Size.SMALL -> PREVIEW_MAX_WIDTH_SMALL_DP
        WidgetModel.Size.LARGE -> PREVIEW_MAX_WIDTH_LARGE_DP
        else -> PREVIEW_MAX_WIDTH_MEDIUM_DP
    }

    private fun loadSampleAsync() {
        val app = applicationContext
        Thread({
            val data = runCatching { StatusWidget.sample(app) }.getOrNull() ?: return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                sampleData = data
                renderPreview()
            }
        }, "widget-preview").apply { isDaemon = true; start() }
    }

    private fun renderPreview() {
        val data = sampleData ?: return
        previewBox.removeAllViews()
        val view = StatusWidget.preview(this, data, draft, previewSize).apply(this, previewBox)
        previewBox.addView(
            view,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
    }

    private fun rebuildMetrics() {
        metricsSupporting.text = getString(R.string.widget_config_metrics_body, draft.metrics.size)
        metricsGroup.removeAllViews()
        val ordered = draft.metrics + WidgetCore.Metric.entries.filter { it !in draft.metrics }
        val activeCount = draft.metrics.size
        val inlineReorder = resources.configuration.screenWidthDp >= 360 && !design.largeFont

        ordered.forEach { metric ->
            val activeIndex = draft.metrics.indexOf(metric)
            val active = activeIndex >= 0
            val label = getString(metricTitle(metric))
            val body = getString(metricBody(metric))
            lateinit var sw: MobileUi.SwitchRow
            sw = design.switchRow(metricIcon(metric), label, body, active) { on ->
                if (on && metric !in draft.metrics && draft.metrics.size >= WidgetCore.MAX_METRICS) {
                    design.haptic(sw.view, Haptic.Reject)
                    design.snackbar(getString(R.string.widget_config_max_metrics, WidgetCore.MAX_METRICS))
                    sw.view.post { rebuildMetrics() }
                    return@switchRow
                }
                val next = draft.toggle(metric)
                if (next !== draft) {
                    draft = next
                    rebuildMetrics()
                    renderPreview()
                }
            }

            if (active && activeCount > 1) {
                val up = design.iconButton(Icon.ChevronDown, getString(R.string.widget_config_move_up, label)) {
                    draft = draft.move(metric, -1)
                    rebuildMetrics()
                    renderPreview()
                }.apply {
                    rotation = 180f
                    isEnabled = activeIndex > 0
                    alpha = if (activeIndex > 0) 1f else 0.3f
                }
                val down = design.iconButton(Icon.ChevronDown, getString(R.string.widget_config_move_down, label)) {
                    draft = draft.move(metric, 1)
                    rebuildMetrics()
                    renderPreview()
                }.apply {
                    isEnabled = activeIndex < activeCount - 1
                    alpha = if (activeIndex < activeCount - 1) 1f else 0.3f
                }
                if (inlineReorder) {
                    up.layoutParams = LinearLayout.LayoutParams(design.dp(40), design.dp(48))
                    down.layoutParams = LinearLayout.LayoutParams(design.dp(40), design.dp(48))
                    (sw.toggle.layoutParams as? LinearLayout.LayoutParams)?.marginStart = design.dp(4)
                    sw.row.end.addView(up, 0)
                    sw.row.end.addView(down, 1)
                    metricsGroup.item(sw.view)
                } else {
                    sw.view.minimumHeight = design.dp(52)
                    sw.view.setPaddingRelative(sw.view.paddingStart, sw.view.paddingTop, sw.view.paddingEnd, 0)
                    sw.view.background = design.ripple(null, design.shape(Color.WHITE, Shape.MD))
                    val controls = design.row().apply {
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setPaddingRelative(design.dp(Space.MD + 44), 0, design.dp(Space.MD), design.dp(Space.XS))
                        addView(up)
                        addView(down)
                    }
                    val container = design.column()
                    container.addView(sw.view, LinearLayout.LayoutParams(-1, -2))
                    container.addView(controls)
                    metricsGroup.item(container)
                }
            } else {
                metricsGroup.item(sw.view)
            }
        }
    }

    private fun resetToDefaults() {
        draft = WidgetCore.Config.DEFAULT
        servicesToggle.select(0, notify = false)
        actionsSwitch.set(draft.showActions, animate = true)
        rebuildMetrics()
        renderPreview()
        design.snackbar(getString(R.string.widget_config_reset_done))
    }

    private fun saveAndClose() {
        if (isInstance) {
            WidgetPrefs.save(this, appWidgetId, draft)
        } else {
            WidgetPrefs.saveDefault(this, draft)
        }
        val app = applicationContext
        Thread({ runCatching { StatusWidget.refresh(app, appWidgetId) } }, "widget").apply { isDaemon = true; start() }
        if (isInstance) setResult(RESULT_OK, resultIntent())
        finish()
    }

    private fun metricIcon(m: WidgetCore.Metric): Icon = when (m) {
        WidgetCore.Metric.BATTERY -> Icon.Battery
        WidgetCore.Metric.TEMP -> Icon.Thermometer
        WidgetCore.Metric.CPU -> Icon.Cpu
        WidgetCore.Metric.RAM -> Icon.Memory
        WidgetCore.Metric.STORAGE -> Icon.Storage
        WidgetCore.Metric.SERVER_UPTIME -> Icon.Clock
        WidgetCore.Metric.PHONE_UPTIME -> Icon.Phone
        WidgetCore.Metric.ATTENTION -> Icon.Alert
        WidgetCore.Metric.RESTARTS -> Icon.Refresh
    }

    private fun metricTitle(m: WidgetCore.Metric): Int = when (m) {
        WidgetCore.Metric.BATTERY -> R.string.widget_metric_battery
        WidgetCore.Metric.TEMP -> R.string.widget_metric_temp
        WidgetCore.Metric.CPU -> R.string.widget_metric_cpu
        WidgetCore.Metric.RAM -> R.string.widget_metric_ram
        WidgetCore.Metric.STORAGE -> R.string.widget_metric_storage
        WidgetCore.Metric.SERVER_UPTIME -> R.string.widget_metric_server_uptime
        WidgetCore.Metric.PHONE_UPTIME -> R.string.widget_metric_phone_uptime
        WidgetCore.Metric.ATTENTION -> R.string.widget_metric_attention
        WidgetCore.Metric.RESTARTS -> R.string.widget_metric_restarts
    }

    private fun metricBody(m: WidgetCore.Metric): Int = when (m) {
        WidgetCore.Metric.BATTERY -> R.string.widget_metric_battery_body
        WidgetCore.Metric.TEMP -> R.string.widget_metric_temp_body
        WidgetCore.Metric.CPU -> R.string.widget_metric_cpu_body
        WidgetCore.Metric.RAM -> R.string.widget_metric_ram_body
        WidgetCore.Metric.STORAGE -> R.string.widget_metric_storage_body
        WidgetCore.Metric.SERVER_UPTIME -> R.string.widget_metric_server_uptime_body
        WidgetCore.Metric.PHONE_UPTIME -> R.string.widget_metric_phone_uptime_body
        WidgetCore.Metric.ATTENTION -> R.string.widget_metric_attention_body
        WidgetCore.Metric.RESTARTS -> R.string.widget_metric_restarts_body
    }

    /** Blocks clicks and focus inside the live RemoteViews preview so buttons do not launch PendingIntents. */
    private class PreviewFrame(ctx: Context) : FrameLayout(ctx) {
        var maxWidthPx: Int = 0

        init {
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isClickable = false
            isFocusable = false
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec)
            val spec = if (maxWidthPx > 0 && width > maxWidthPx) {
                MeasureSpec.makeMeasureSpec(maxWidthPx, MeasureSpec.EXACTLY)
            } else {
                widthSpec
            }
            super.onMeasure(spec, heightSpec)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = true
    }

    companion object {
        private const val STATE_DRAFT = "draft"
        private const val STATE_PREVIEW_SIZE = "preview_size"
        private val PREVIEW_SIZES = listOf(WidgetModel.Size.SMALL, WidgetModel.Size.MEDIUM, WidgetModel.Size.LARGE)
        private const val PREVIEW_HEIGHT_SMALL_DP = 76
        private const val PREVIEW_HEIGHT_MEDIUM_DP = 160
        private const val PREVIEW_HEIGHT_LARGE_DP = 280
        private const val PREVIEW_MAX_WIDTH_SMALL_DP = 220
        private const val PREVIEW_MAX_WIDTH_MEDIUM_DP = 360
        private const val PREVIEW_MAX_WIDTH_LARGE_DP = 380
    }
}
