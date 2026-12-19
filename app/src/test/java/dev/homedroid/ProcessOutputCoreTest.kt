package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.IOException

class ProcessOutputCoreTest {
    /** Serves [text], then fails the next read like a pipe closed under the reader (#262). */
    private class BreaksAfter(text: String, private val error: IOException) : InputStream() {
        private val data = ByteArrayInputStream(text.toByteArray())
        override fun read(): Int = data.read().takeIf { it >= 0 } ?: throw error
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            data.read(b, off, len).takeIf { it > 0 } ?: throw error
    }

    @Test fun readsEveryLineToTheEnd() {
        val lines = mutableListOf<String>()
        ProcessOutputCore.drainLines(ByteArrayInputStream("one\ntwo\nthree".toByteArray())) { lines += it }
        assertEquals(listOf("one", "two", "three"), lines)
    }

    @Test fun emptyStreamCallsNothing() {
        val lines = mutableListOf<String>()
        ProcessOutputCore.drainLines(ByteArrayInputStream(ByteArray(0))) { lines += it }
        assertEquals(emptyList<String>(), lines)
    }

    @Test fun interruptedReadKeepsLinesAndDoesNotThrow() {
        val lines = mutableListOf<String>()
        ProcessOutputCore.drainLines(BreaksAfter("a\nb\n", InterruptedIOException("read interrupted by close()"))) { lines += it }
        assertEquals(listOf("a", "b"), lines)
    }

    @Test fun readerThreadSurvivesABrokenPipe() {
        var uncaught: Throwable? = null
        val lines = mutableListOf<String>()
        val t = ProcessOutputCore.reader("test-reader", BreaksAfter("x\n", IOException("Stream closed"))) { synchronized(lines) { lines += it } }
        t.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> uncaught = e }
        t.join(2000)
        assertFalse(t.isAlive)
        assertEquals(null, uncaught)
        assertEquals(listOf("x"), synchronized(lines) { lines.toList() })
    }
}
