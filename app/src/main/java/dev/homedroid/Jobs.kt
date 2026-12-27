package dev.homedroid

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException

/** State of the current (or last) app install/uninstall, shown by [AppsActivity]. */
object Jobs {
    @Volatile var title: String? = null; private set
    @Volatile var running = false; private set
    @Volatile var error: String? = null; private set
    val log = LogRing(400)
    @Volatile private var jobTitle: String? = null
    /** What the job is working on (an app's name), shown in the progress label; null when not one thing. */
    @Volatile var subject: String? = null; private set
    private val clockMs = { System.nanoTime() / 1_000_000 }
    private val tracker = JobProgressCore.Tracker(clockMs)
    /** How far the current download or install step is, or null when nothing reports it (the UI then shows an indeterminate bar). */
    val progress: JobProgressCore.Progress? get() = tracker.current

    private var queued = 0
    @Volatile private var jobThread: Thread? = null

    /** Includes jobs accepted by the installer that haven't started yet. */
    val busy: Boolean @Synchronized get() = running || queued > 0

    /** Checks admission and submits under the same lock, so concurrent requests can't both see an idle queue. */
    @Synchronized
    fun <T> enqueue(executor: ExecutorService, onlyIfIdle: Boolean = false, block: () -> T): FutureTask<T>? {
        if (onlyIfIdle && busy) return null
        val task = QueuedJob(block)
        queued++
        try {
            executor.execute(task)
        } catch (_: RejectedExecutionException) {
            queued--
            return null
        }
        return task
    }

    /** Releases tasks returned by shutdownNow that will never have their run method called. */
    fun shutdown(executor: ExecutorService) {
        var dropped = 0
        for (task in executor.shutdownNow()) {
            if (task is QueuedJob<*>) {
                task.cancel(false)
                release()
                dropped++
            }
        }
        // The requester was told "accepted": leave a trace instead of the job vanishing.
        if (dropped > 0) line("── stopped before ${dropped} queued job${if (dropped == 1) "" else "s"} could run")
    }

    @Synchronized private fun release() {
        queued--
    }

    private class QueuedJob<T>(block: () -> T) : FutureTask<T>(Callable {
        try {
            block()
        } catch (e: Throwable) {
            if (running && jobThread === Thread.currentThread()) finish(e.message ?: e.toString())
            throw e
        }
    }) {
        override fun run() {
            try {
                super.run()
            } finally {
                release()
            }
        }
    }

    fun begin(title: String, subject: String? = null) {
        this.title = title
        jobTitle = title
        this.subject = subject
        tracker.clear()
        error = null
        jobThread = Thread.currentThread()
        running = true
        log.add("── $title")
    }

    fun step(title: String, subject: String? = this.subject) {
        this.title = title
        this.subject = subject
        tracker.clear()
        log.add("── $title")
    }

    /** Ends the job; the title goes back to the job's own, not its last step. */
    fun finish(error: String?) {
        jobTitle?.let { title = it }
        this.error = error
        jobThread = null
        running = false
        tracker.clear()
        log.add(if (error == null) "── done" else "── failed: $error")
        // A finished job's output is written now, not at the next interval: the app may be
        // updated or killed straight after.
        log.flush()
    }

    fun line(s: String) = log.add(s)

    /** Reports bytes of a download or copy; ignored when no job runs. Cheap and throttled: call it per chunk. */
    fun reportBytes(done: Long, total: Long?, phase: String = JobProgressCore.PHASE_DOWNLOAD, subject: String? = this.subject) {
        if (running) tracker.report(phase, subject, JobProgressCore.UNIT_BYTES, done, total)
    }

    /** Reports a reading parsed from a helper's output (see [JobProgressCore.parseLine]). */
    fun report(update: JobProgressCore.Update) {
        if (running) tracker.report(update.phase, subject, update.unit, update.done, update.total)
    }

    /** Forgets the current reading, for the next download in the same step (a second image). */
    fun clearProgress() = tracker.clear()
}
