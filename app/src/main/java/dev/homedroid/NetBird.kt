package dev.homedroid

import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONObject
import java.io.File

/**
 * NetBird in userspace mode: joins the phone to a NetBird network without root or a VPN slot.
 *
 * netbirdd (native/netbirdd) embeds the NetBird client and listens on the phone's NetBird
 * address only on the ports it's given (the dashboard, SSH and the installed web apps; see
 * [Services.netbirdPorts]), relaying each connection to 127.0.0.1 on the same port. Loopback-only
 * services stay closed to peers. The network's access policies decide which peers may connect. All settings are flags, so changing them restarts the process. The setup key goes
 * through the environment so it doesn't show up in `ps`.
 */
class NetBird(private val p: Paths, private val c: Config) {
    val dir = File(p.root, "netbird")
    private val socket = File(dir, "netbirdd.sock")

    fun spec(runtime: NetBirdRuntime, ports: Collection<Int>): Spec {
        dir.mkdirs()
        val cmd = listOf(runtime.linker) +
            NetBirdCore.command(runtime.bin.path, dir.path, socket.path, c.netbirdHostname, c.netbirdManagementUrl, c.netbirdProxy, ports)
        return Spec(NetBirdCore.SERVICE, cmd, mapOf("NB_SETUP_KEY" to c.netbirdSetupKey))
    }

    /**
     * What the dashboard shows: state, address, name and peers; see netbirdd's /status. Comes
     * from [cache], so GET /api/modules never waits on the daemon's socket.
     */
    fun status(): JSONObject = cache.get()

    private fun fetch(): JSONObject = get("/status")?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?: JSONObject().put("state", "Stopped")

    /** GET over the Unix socket; netbirdd answers from memory, so a short timeout is enough. */
    private fun get(path: String): String? = try {
        LocalSocket().use { s ->
            s.connect(LocalSocketAddress(socket.path, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = 1000
            s.outputStream.write("GET $path HTTP/1.0\r\nHost: netbirdd\r\n\r\n".toByteArray())
            val text = s.inputStream.readBytes().toString(Charsets.UTF_8)
            val status = text.substringBefore("\r\n").split(' ').getOrNull(1)
            if (status == "200") text.substringAfter("\r\n\r\n") else null
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        // One per process: Dashboard makes a new NetBird for each request. Its socket path is fixed.
        @Volatile private var shared: NetBirdCore.StatusCache<JSONObject>? = null
    }

    private val cache: NetBirdCore.StatusCache<JSONObject>
        get() = shared ?: synchronized(NetBird::class) {
            shared ?: NetBirdCore.StatusCache(JSONObject().put("state", "Starting"), maxAgeMs = 2000, fetch = ::fetch).also { shared = it }
        }
}
