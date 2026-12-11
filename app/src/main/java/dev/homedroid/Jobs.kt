package dev.homedroid

/** State of the current (or last) app install/uninstall, shown by [AppsActivity]. */
object Jobs {
    @Volatile var title: String? = null; private set
    @Volatile var running = false; private set
    @Volatile var error: String? = null; private set
    val log = LogRing(400)
    @Volatile private var jobTitle: String? = null

    fun begin(title: String) {
        this.title = title
        jobTitle = title
        error = null
        running = true
        log.add("── $title")
    }

    fun step(title: String) {
        this.title = title
        log.add("── $title")
    }

    /** Ends the job; the title goes back to the job's own, not its last step. */
    fun finish(error: String?) {
        jobTitle?.let { title = it }
        this.error = error
        running = false
        log.add(if (error == null) "── done" else "── failed: $error")
        // A finished job's output is written now, not at the next interval: the app may be
        // updated or killed straight after.
        log.flush()
    }

    fun line(s: String) = log.add(s)
}
