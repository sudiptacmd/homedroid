package dev.homedroid

import org.json.JSONObject
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Progress of the running install/update job: what is being fetched and how far along it is.
 * Pure logic (no Android imports): the throttled, monotonic [Tracker] that [Jobs] holds, the
 * parser for the progress lines helpers write (apk's `--progress-fd` and the wget shim), and the
 * byte formatting the phone and the dashboard both show.
 */
object JobProgressCore {
    /** Bytes of a file or image being downloaded: "Downloading AdGuard Home". */
    const val PHASE_DOWNLOAD = "download"
    /** apk fetching packages. A ratio, not bytes: apk weighs each package by bytes plus a constant. */
    const val PHASE_PACKAGES_DOWNLOAD = "packages-download"
    /** apk unpacking and installing packages (also apk 2.x, which does not name its stage). */
    const val PHASE_PACKAGES_INSTALL = "packages-install"
    /** Data copied from another phone. */
    const val PHASE_COPY = "copy"

    const val UNIT_BYTES = "bytes"
    /** Only a ratio of two unitless numbers is known: show a percentage. */
    const val UNIT_RATIO = "ratio"

    /** Prefix of the progress lines helper scripts print; they never reach the log. */
    const val MARKER = "@@homedroid-progress"

    /** Progress is published at most this often (except a phase change and completion). */
    const val MIN_INTERVAL_MS = 250L

    /** Where the progress shims (apk, wget) live inside Alpine; put first on PATH for a job. */
    const val SHIM_DIR = "/usr/local/lib/homedroid/shim"
    /** Environment variable that switches the shims on. Without it they run the real program unchanged. */
    const val SHIM_ENV = "HOMEDROID_JOB"

    class Progress(
        val phase: String,
        val subject: String?,
        val unit: String,
        val done: Long,
        /** Null when unknown (a download without Content-Length). */
        val total: Long?,
    ) {
        /** Whole percent, or null when the total is unknown. */
        val percent: Int? get() = percent(done, total)

        /** Share done in 0..1 for a determinate bar, or null when the total is unknown (indeterminate). */
        val fraction: Float?
            get() {
                val t = total?.takeIf { it > 0 } ?: return null
                return (done.coerceIn(0, t).toDouble() / t).toFloat()
            }

        fun toJson(): JSONObject = JSONObject()
            .put("phase", phase)
            .put("subject", subject ?: JSONObject.NULL)
            .put("unit", unit)
            .put("done", done)
            .put("total", total ?: JSONObject.NULL)
            .put("percent", percent ?: JSONObject.NULL)
    }

    /** One progress reading, before it is attached to a subject. */
    class Update(val phase: String, val unit: String, val done: Long, val total: Long?)

    /** Whole percent in 0..100, or null when [total] is unknown or not positive. */
    fun percent(done: Long, total: Long?): Int? {
        if (total == null || total <= 0) return null
        val d = done.coerceIn(0, total)
        // Divide first for totals near Long.MAX_VALUE, where d * 100 would overflow.
        return if (total > Long.MAX_VALUE / 100) (d / (total / 100)).toInt().coerceAtMost(100) else (d * 100 / total).toInt()
    }

    /** "12.4 MB" style size. The unit is chosen by [unitOf] so a pair like "0.3 MB / 31.0 MB" shares one. */
    fun formatBytes(bytes: Long, locale: Locale, unitOf: Long = bytes): String {
        val b = bytes.coerceAtLeast(0)
        return when {
            unitOf >= GB -> String.format(locale, "%.1f GB", b.toDouble() / GB)
            unitOf >= MB -> String.format(locale, "%.1f MB", b.toDouble() / MB)
            unitOf >= KB -> String.format(locale, "%.0f KB", b.toDouble() / KB)
            else -> String.format(locale, "%d B", b)
        }
    }

    /** "12.4 MB / 31.0 MB", or "12.4 MB" when the total is unknown (the caller shows the pair or the single). */
    fun formatPair(done: Long, total: Long?, locale: Locale): Pair<String, String?> {
        val unitOf = total?.takeIf { it > 0 } ?: done
        return formatBytes(done, locale, unitOf) to total?.takeIf { it > 0 }?.let { formatBytes(it, locale, unitOf) }
    }

    private const val KB = 1L shl 10
    private const val MB = 1L shl 20
    private const val GB = 1L shl 30

    /** apk 3 names the stage of each progress run: `fetch` (apk fetch), `download` and `install` today. */
    private val APK_LINE = Regex("""^(\d{1,18})/(\d{1,18})(?: ([a-z][a-z-]*))?$""")
    private val BYTES_LINE = Regex("""^${Regex.escape(MARKER)} bytes\s+(\d{1,18})\s+(\d{1,18})$""")

    /**
     * Reads a progress line, or returns null for an ordinary log line. Two formats:
     *  - apk-tools' `--progress-fd` output, `done/total` (apk 2.x) or `done/total stage` (apk 3.x, stage
     *    `download`, `install` or `fetch`): the numbers are weights, so only the ratio is meaningful. Any
     *    stage word is accepted (and anything but `download` counts as installing) so that a stage added
     *    later can never leak one log line per progress tick.
     *  - `@@homedroid-progress bytes <done> <total>` from the wget shim; total 0 means unknown.
     */
    fun parseLine(line: String): Update? {
        val s = line.trim()
        BYTES_LINE.matchEntire(s)?.let { m ->
            val total = m.groupValues[2].toLong()
            return Update(PHASE_DOWNLOAD, UNIT_BYTES, m.groupValues[1].toLong(), total.takeIf { it > 0 })
        }
        val m = APK_LINE.matchEntire(s) ?: return null
        val done = m.groupValues[1].toLong()
        val total = m.groupValues[2].toLong()
        if (total <= 0 || done > total) return null
        val phase = if (m.groupValues[3] == "download") PHASE_PACKAGES_DOWNLOAD else PHASE_PACKAGES_INSTALL
        return Update(phase, UNIT_RATIO, done, total)
    }

    /**
     * Holds the latest published [Progress]. Readings are clamped (never negative, never above a known
     * total), monotonic within one phase and subject, and published at most every [minIntervalMs]
     * (a new phase, the first reading and completion always publish), so a fast download does not
     * make the 5-second status polls or the UI do per-chunk work. Thread-safe.
     */
    class Tracker(private val now: () -> Long, private val minIntervalMs: Long = MIN_INTERVAL_MS) {
        @Volatile var current: Progress? = null
            private set
        private var latest: Progress? = null
        private var lastPublish = 0L

        /** Records a reading; returns true when it became the published [current]. */
        @Synchronized
        fun report(phase: String, subject: String?, unit: String, done: Long, total: Long?): Boolean {
            val t = total?.takeIf { it > 0 }
            var d = done.coerceAtLeast(0)
            if (t != null && d > t) d = t
            val base = latest
            val sameStream = base != null && base.phase == phase && base.subject == subject && base.unit == unit
            if (sameStream && d < base!!.done) d = base.done
            val next = Progress(phase, subject, unit, d, t)
            latest = next
            val complete = t != null && d >= t
            val time = now()
            val publish = current == null || !sameStream || complete || time - lastPublish >= minIntervalMs
            if (publish) {
                current = next
                lastPublish = time
            }
            return publish
        }

        @Synchronized
        fun clear() {
            latest = null
            current = null
            lastPublish = 0L
        }
    }

    /** Counts the bytes read through it, for download progress. [onRead] gets the running total. */
    class CountingInputStream(input: InputStream, private val onRead: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) { count++; onRead(count) }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) { count += n; onRead(count) }
            return n
        }

        override fun skip(n: Long): Long {
            val s = super.skip(n)
            if (s > 0) { count += s; onRead(count) }
            return s
        }
    }
}
