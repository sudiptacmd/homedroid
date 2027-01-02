package dev.homedroid

import java.net.InetAddress

/** Counts open connections per address and refuses more than [max] at once; 0 means no limit. Loopback is never limited. */
class ConnectionLimit(private val max: Int) {
    private val open = HashMap<InetAddress, Int>()

    inner class Slot internal constructor(private val address: InetAddress?) {
        private var left = address == null

        /** Stops counting this connection; calling it again does nothing. */
        fun leave() = synchronized(open) {
            if (left) return@synchronized
            left = true
            val n = open.getValue(address!!) - 1
            if (n > 0) open[address] = n else open.remove(address)
        }
    }

    /** A slot for a new connection from [address], or null when it has [max] already. */
    fun enter(address: InetAddress?): Slot? = synchronized(open) {
        if (max <= 0 || address == null || address.isLoopbackAddress) return@synchronized Slot(null)
        val n = open[address] ?: 0
        if (n >= max) return@synchronized null
        open[address] = n + 1
        Slot(address)
    }

    /** Addresses being counted now. */
    val size: Int get() = synchronized(open) { open.size }
}
