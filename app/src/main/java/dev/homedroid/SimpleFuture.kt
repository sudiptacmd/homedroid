package dev.homedroid

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The [java.util.concurrent.CompletableFuture] stand-in for Android 5, which doesn't have
 * CompletableFuture (API 24). Only the pieces the app uses: completion, [getNow], timeout
 * [get], [thenApply] chains and [allOf] joins. Completed futures run their continuations
 * inline; pending ones run them on the completing thread.
 */
class SimpleFuture<T> {

    private val done = CountDownLatch(1)
    private val lock = Any()
    private var value: Any? = null
    private var callbacks: MutableList<(Any?) -> Unit> = ArrayList()

    /** Completes this future with [v]; the first call wins. */
    fun complete(v: T?) {
        synchronized(lock) {
            if (done.count == 0L) return
            value = v
            done.countDown()
        }
        runCallbacks()
    }

    /** The value if this future is done, [default] otherwise; never blocks. */
    fun getNow(default: T?): T? {
        if (done.count != 0L) return default
        @Suppress("UNCHECKED_CAST")
        return value as? T ?: default
    }

    /** True once this future has completed (successfully, with a value or null); never blocks. */
    val isDone: Boolean
        get() = done.count == 0L

    /** Waits up to [timeout] for completion, then returns the value or throws [TimeoutException]. */
    fun get(timeout: Long, unit: TimeUnit): T {
        if (!done.await(timeout, unit)) throw TimeoutException("timed out after $timeout $unit")
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    /** Waits for completion without a timeout; returns the value. */
    fun get(): T {
        done.await()
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    /** Like [java.util.concurrent.CompletableFuture.whenComplete]: runs [handler] once done, with the value (or null). */
    fun whenComplete(handler: (T?, Throwable?) -> Unit): SimpleFuture<T> {
        val run: (Any?) -> Unit = { v ->
            @Suppress("UNCHECKED_CAST")
            runCatching { handler(v as? T, null) }
        }
        var ready = false
        var v: Any? = null
        synchronized(lock) {
            if (done.count == 0L) {
                ready = true
                v = value
            } else {
                callbacks.add(run)
            }
        }
        if (ready) run(v)
        return this
    }

    /** Maps this future's value into another; runs inline when this is already done. */
    fun <R> thenApply(mapper: (T?) -> R): SimpleFuture<R> {
        val out = SimpleFuture<R>()
        val run: (Any?) -> Unit = { v ->
            @Suppress("UNCHECKED_CAST")
            out.complete(runCatching { mapper(v as? T) }.getOrNull())
        }
        var ready = false
        var v: Any? = null
        synchronized(lock) {
            if (done.count == 0L) {
                ready = true
                v = value
            } else {
                callbacks.add(run)
            }
        }
        if (ready) run(v)
        return out
    }

    private fun runCallbacks() {
        val toRun: List<(Any?) -> Unit>
        synchronized(lock) {
            toRun = callbacks.toList()
            callbacks.clear()
        }
        val v = value
        toRun.forEach { runCatching { it(v) } }
    }

    private fun awaitDone() {
        done.await()
    }

    companion object {
        /** A future already completed with [value]. */
        fun <T> completedFuture(value: T?): SimpleFuture<T> = SimpleFuture<T>().apply { complete(value) }

        /**
         * Joins [futures] like [java.util.concurrent.CompletableFuture.allOf]: completes once
         * every one of them has (an empty list completes immediately), passing null along.
         */
        fun allOf(vararg futures: SimpleFuture<*>): SimpleFuture<Any?> {
            val out = SimpleFuture<Any?>()
            if (futures.isEmpty()) {
                out.complete(null)
                return out
            }
            Thread({
                futures.forEach { it.awaitDone() }
                out.complete(null)
            }, "simplefuture-join").apply { isDaemon = true }.start()
            return out
        }
    }
}
