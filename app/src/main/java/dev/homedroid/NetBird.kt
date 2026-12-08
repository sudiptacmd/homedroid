package dev.homedroid

import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONObject
import java.io.File

/**
 * NetBird in userspace mode: joins the phone to a NetBird network without root or a VPN slot.
 *
 * netbirdd (native/netbirdd) embeds the NetBird client with local forwarding on, so a
 * connection to the phone's NetBird address reaches 127.0.0.1 on the same port and every
 * module is reachable at <netbird-ip>:<port>; the network's access policies decide who may
 * connect. All settings are flags, so changing them restarts the process. The setup key goes
 * through the environment so it doesn't show up in `ps`.
 */
class NetBird(private val p: Paths, private val c: Config) {
    val dir = File(p.root, "netbird")
    private val socket = File(dir, "netbirdd.sock")

    fun spec(): Spec {
        dir.mkdirs()
        val cmd = NetBirdCore.command(p.exe("netbirdd"), dir.path, socket.path, c.netbirdHostname, c.netbirdManagementUrl, c.netbirdProxy)
        return Spec("netbirdd", cmd, mapOf("NB_SETUP_KEY" to c.netbirdSetupKey))
    }

    /** What the dashboard shows: state, address, name and peers; see netbirdd's /status. */
    fun status(): JSONObject = get("/status")?.let { runCatching { JSONObject(it) }.getOrNull() }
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
}
