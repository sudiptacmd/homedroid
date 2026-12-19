package dev.homedroid

import java.io.IOException
import java.io.InputStream

/**
 * Background readers for a child process's output. When the process is destroyed (for example after a
 * timeout), Android closes its pipe under the reader, and readLine() throws InterruptedIOException. An
 * uncaught exception in a plain Thread ends the whole app ("Homedroid keeps stopping", #262), so the
 * readers here stop quietly at the end of the stream or at the first read error.
 */
object ProcessOutputCore {
    /** Calls [sink] for each line of [stream] until it ends or fails; never throws an IOException. */
    fun drainLines(stream: InputStream, sink: (String) -> Unit) {
        try {
            stream.bufferedReader().forEachLine(sink)
        } catch (_: IOException) {
            // The process ended or was destroyed: keep the lines read so far.
        }
    }

    /** Starts a daemon thread named [name] that drains [stream] into [sink]. */
    fun reader(name: String, stream: InputStream, sink: (String) -> Unit): Thread =
        Thread({ drainLines(stream, sink) }, name).apply { isDaemon = true; start() }
}
