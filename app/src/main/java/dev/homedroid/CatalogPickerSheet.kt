package dev.homedroid

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout

/**
 * Reusable Material 3 multi-select catalog picker sheet for offline libraries
 * (Kiwix ZIMs, Protomaps .pmtiles, and future modules). Provides Explore/Installed tabs,
 * filter pills, search, >=48dp highlighted selectable cards, persistent multi-selection,
 * confirmation dialog and delete actions.
 */
object CatalogPickerSheet {
    data class InstalledItem(
        val key: String,
        val title: String,
        val sizeText: String,
    )

    data class CatalogItem<T>(
        val key: String,
        val title: String,
        val subtitle: String,
        val meta: String,
        val sizeBytes: Long,
        val payload: T,
    )

    data class FilterOption(
        val value: String,
        val label: String,
    )

    data class Spec<T>(
        val title: String,
        val freeText: () -> String,
        val searchLabel: String,
        val searchHint: String,
        val searchButton: String,
        val loadingText: String,
        val noResultsText: String,
        val installedEmptyText: String,
        val installedBadgeText: String,
        val selectedNoneText: String,
        val selectedSummaryText: (count: Int, totalBytes: Long) -> String,
        val clearText: String,
        val downloadButtonText: (count: Int) -> String,
        val deleteButtonText: String,
        val deleteTitle: (key: String) -> String,
        val deleteMessage: String,
        val deletedToast: (key: String) -> String,
        val catalogFailedText: (error: String) -> String,
        val confirmTitle: (count: Int) -> String,
        val confirmMessage: (items: List<CatalogItem<T>>) -> String,
        val confirmAction: String,
        val filters: List<FilterOption>,
        val initialFilterIndex: Int = 0,
        val listInstalled: () -> List<InstalledItem>,
        val deleteInstalled: (key: String) -> Unit,
        val fetchCatalog: (query: String, filter: String) -> List<CatalogItem<T>>,
        val onConfirmDownload: (items: List<CatalogItem<T>>) -> Unit,
    )

    fun <T> show(activity: Activity, design: MobileUi, ui: Handler, spec: Spec<T>) {
        val p = design.p
        val noNewlines = InputFilter { src, _, _, _, _, _ -> src.replace(Regex("[\\r\\n]+"), " ") }
        val s = design.sheet(spec.title, spec.freeText())

        val selected = LinkedHashMap<String, CatalogItem<T>>()
        var installedKeys = emptySet<String>()
        var lastEntries = emptyList<CatalogItem<T>>()
        var currentFilter = spec.filters.getOrElse(spec.initialFilterIndex) { spec.filters.first() }.value
        var activeTab = 0 // 0 = Explore, 1 = Installed

        val browsePane = design.column()
        val installedPane = design.column().apply { visibility = View.GONE }

        val initialInstalledCount = spec.listInstalled().size
        val tabSeg = design.segmented(
            listOf(
                activity.getString(R.string.catalog_picker_tab_browse),
                activity.getString(R.string.catalog_picker_tab_installed, initialInstalledCount),
            ),
            0,
        ) { idx ->
            activeTab = idx
            browsePane.visibility = if (idx == 0) View.VISIBLE else View.GONE
            installedPane.visibility = if (idx == 1) View.VISIBLE else View.GONE
        }
        s.body.addView(tabSeg.view, design.lp(bottom = Space.MD))
        s.body.addView(browsePane)
        s.body.addView(installedPane)

        val searchField = design.field(browsePane, spec.searchLabel, "", hint = spec.searchHint)
        searchField.edit.filters = arrayOf(noNewlines)

        val resultsBox = design.column()
        val selSummary = design.text(spec.selectedNoneText, TypeStyle.BodySmall, p.onSurfaceVariant)
        lateinit var clearBtn: UiButton
        lateinit var downloadBtn: UiButton

        fun cardBg(selectedState: Boolean) = GradientDrawable().apply {
            cornerRadius = design.dp(12).toFloat()
            setColor(if (selectedState) p.primaryContainer else p.surfaceContainer)
            setStroke(design.dp(1), if (selectedState) p.primary else p.outlineVariant)
        }

        fun updateSelectionUi() {
            val count = selected.size
            val total = selected.values.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            selSummary.text = if (count == 0) spec.selectedNoneText else spec.selectedSummaryText(count, total)
            clearBtn.visibility = if (count > 0) View.VISIBLE else View.GONE
            downloadBtn.text = spec.downloadButtonText(count)
            downloadBtn.isEnabled = count > 0 && !Jobs.running
        }

        fun renderCatalog(entries: List<CatalogItem<T>>) {
            lastEntries = entries
            resultsBox.removeAllViews()
            if (entries.isEmpty()) {
                resultsBox.addView(design.text(spec.noResultsText, TypeStyle.BodyMedium, p.onSurfaceVariant))
                return
            }
            for (entry in entries) {
                val have = entry.key in installedKeys
                val isPicked = !have && selected.containsKey(entry.key)
                val row = design.row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = design.dp(56)
                    setPadding(design.dp(Space.MD), design.dp(Space.SM), design.dp(Space.MD), design.dp(Space.SM))
                    background = cardBg(isPicked)
                }
                if (!have) {
                    val cb = CheckBox(activity).apply {
                        isChecked = isPicked
                        minimumWidth = design.dp(48)
                        minimumHeight = design.dp(48)
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selected[entry.key] = entry else selected.remove(entry.key)
                            row.background = cardBg(checked)
                            updateSelectionUi()
                        }
                    }
                    row.addView(cb, design.lp(-2, -2, end = Space.XS))
                    row.setOnClickListener { cb.isChecked = !cb.isChecked }
                }
                val col = design.column()
                col.addView(design.text(entry.title, TypeStyle.BodyLarge))
                if (entry.subtitle.isNotBlank()) {
                    col.addView(design.text(entry.subtitle, TypeStyle.BodySmall, p.onSurfaceVariant))
                }
                if (entry.meta.isNotBlank()) {
                    col.addView(design.text(entry.meta, TypeStyle.BodySmall, p.onSurfaceVariant))
                }
                row.addView(col, design.lp(0, -2, 1f))
                if (have) {
                    val badge = design.pill(spec.installedBadgeText, Tone.Success)
                    row.addView(badge.view, design.lp(-2, -2, start = Space.SM))
                }
                resultsBox.addView(row, design.lp(bottom = Space.SM))
            }
        }

        fun renderInstalled() {
            val files = spec.listInstalled()
            installedKeys = files.map { it.key }.toSet()
            for (k in installedKeys) selected.remove(k)
            installedPane.removeAllViews()
            if (files.isEmpty()) {
                installedPane.addView(design.text(spec.installedEmptyText, TypeStyle.BodyMedium, p.onSurfaceVariant))
            } else {
                for (f in files) {
                    val row = design.row().apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = design.dp(56)
                        setPadding(design.dp(Space.MD), design.dp(Space.SM), design.dp(Space.SM), design.dp(Space.SM))
                        background = cardBg(false)
                    }
                    val col = design.column()
                    col.addView(design.text(f.title, TypeStyle.BodyMedium))
                    col.addView(design.text(f.sizeText, TypeStyle.BodySmall, p.onSurfaceVariant))
                    row.addView(col, design.lp(0, -2, 1f))
                    row.addView(design.button(spec.deleteButtonText, ButtonKind.Text, compact = true) {
                        design.confirm(
                            spec.deleteTitle(f.key),
                            spec.deleteMessage,
                            spec.deleteButtonText,
                            destructive = true,
                        ) {
                            runCatching { spec.deleteInstalled(f.key) }
                                .onSuccess {
                                    design.snackbar(spec.deletedToast(f.key))
                                    renderInstalled()
                                    renderCatalog(lastEntries)
                                }
                                .onFailure { err -> design.snackbar(err.message ?: "Delete failed") }
                        }
                    })
                    installedPane.addView(row, design.lp(bottom = Space.SM))
                }
            }
            updateSelectionUi()
        }

        fun loadCatalog() {
            resultsBox.removeAllViews()
            resultsBox.addView(design.text(spec.loadingText, TypeStyle.BodySmall, p.onSurfaceVariant))
            val q = searchField.value
            val f = currentFilter
            Thread {
                val res = runCatching { spec.fetchCatalog(q, f) }
                ui.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    res.onSuccess { renderCatalog(it) }
                        .onFailure { err ->
                            resultsBox.removeAllViews()
                            resultsBox.addView(
                                design.text(
                                    spec.catalogFailedText(err.message ?: "network error"),
                                    TypeStyle.BodySmall,
                                    p.error,
                                )
                            )
                        }
                }
            }.start()
        }

        val filterSeg = design.segmented(spec.filters.map { it.label }, spec.initialFilterIndex) { idx ->
            currentFilter = spec.filters[idx].value
            loadCatalog()
        }
        browsePane.addView(filterSeg.view, design.lp(top = Space.SM, bottom = Space.SM))
        browsePane.addView(
            design.button(spec.searchButton, ButtonKind.Tonal, compact = true) { loadCatalog() },
            design.lp(-2, -2, bottom = Space.MD),
        )
        browsePane.addView(resultsBox, design.lp(bottom = Space.MD))

        browsePane.addView(selSummary, design.lp(top = Space.XS, bottom = Space.SM))
        val actRow = design.row().apply { gravity = Gravity.CENTER_VERTICAL }
        clearBtn = design.button(spec.clearText, ButtonKind.Text, compact = true) {
            selected.clear()
            updateSelectionUi()
            renderCatalog(lastEntries)
        }
        downloadBtn = design.button(spec.downloadButtonText(0), ButtonKind.Filled, compact = true) {
            if (Jobs.running) {
                design.snackbar("Another job is already running")
                return@button
            }
            val items = selected.values.toList()
            if (items.isEmpty()) return@button
            design.confirm(
                spec.confirmTitle(items.size),
                spec.confirmMessage(items),
                spec.confirmAction,
            ) {
                spec.onConfirmDownload(items)
                s.close()
            }
        }
        actRow.addView(clearBtn, design.lp(-2, -2, end = Space.SM))
        actRow.addView(downloadBtn, design.lp(0, -2, 1f))
        browsePane.addView(actRow, design.lp(bottom = Space.MD))

        renderInstalled()
        loadCatalog()
        s.show()
    }
}
