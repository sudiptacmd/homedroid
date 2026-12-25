package dev.homedroid

import android.content.Context
import android.os.Build
import java.io.File
import java.security.KeyFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * The dashboard's HTTPS: this phone's certificate authority (see [TlsCore]) and the server
 * certificate it keeps current for the phone's addresses. The root is what you install on your
 * devices; its key was thrown away when it signed the intermediate, whose key is kept encrypted
 * with the Android Keystore ([SecretStore]), as is the server certificate's key. The server
 * certificate is renewed when an address changes or it gets old, without restarting anything.
 */
class HttpsGateway(ctx: Context, paths: Paths) {
    private val dir = File(paths.root, "https").also { it.mkdirs() }
    private val secrets = SecretStore(ctx.getSharedPreferences("https", Context.MODE_PRIVATE))
    private val rootFile = File(dir, ROOT)
    private val interFile = File(dir, "intermediate.der")
    private val serverFile = File(dir, "server.der")

    val authority: TlsCore.Authority = loadOrCreate()
    val keys: TlsCore.ServerKeys
    val ssl get() = TlsCore.sslContext(keys)

    init {
        val existing = runCatching {
            TlsCore.ServerKeys(arrayOf(TlsCore.parse(serverFile.readBytes()), authority.intermediate),
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(
                    Base64.getDecoder().decode(secrets.get("server_key") ?: error("no key")))))
        }.getOrNull()
        keys = existing ?: issue(null)
        refresh()
    }

    private fun loadOrCreate(): TlsCore.Authority {
        val stored = runCatching {
            val key = secrets.get("intermediate_key") ?: error("no key")
            TlsCore.Authority(TlsCore.parse(rootFile.readBytes()), TlsCore.parse(interFile.readBytes()),
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(key))))
        }.getOrNull()
        if (stored != null) return stored
        // New (or unreadable, say after the Keystore was reset): a new authority, to be installed again.
        val a = TlsCore.newAuthority("Homedroid CA · ${Build.MODEL}", System.currentTimeMillis())
        secrets.put("intermediate_key", Base64.getEncoder().encodeToString(a.key.encoded))
        writeDurably(interFile, a.intermediate.encoded)
        writeDurably(rootFile, a.root.encoded)
        serverFile.delete()
        secrets.remove("server_key")
        Jobs.line("HTTPS: made a new certificate authority for this phone; install it on your devices (Settings → HTTPS)")
        return a
    }

    /** The phone's addresses that the authority may vouch for, and localhost. */
    fun names(): List<String> = (Device.localIps().filter(TlsCore::permitted) + listOf("127.0.0.1", "localhost")).distinct()

    /** A new server certificate if an address changed or it is getting old; cheap otherwise. */
    @Synchronized fun refresh() {
        if (TlsCore.needsNew(keys.chain.firstOrNull(), authority.intermediate, names(), System.currentTimeMillis())) issue(keys)
    }

    private fun issue(into: TlsCore.ServerKeys?): TlsCore.ServerKeys {
        val k = TlsCore.newKeyPair()
        val cert = TlsCore.parse(TlsCore.issueServer(k.public, authority.intermediate, authority.key, names(), System.currentTimeMillis()))
        secrets.put("server_key", Base64.getEncoder().encodeToString(k.private.encoded))
        writeDurably(serverFile, cert.encoded)
        val chain = arrayOf(cert, authority.intermediate)
        return into?.also { it.chain = chain; it.key = k.private } ?: TlsCore.ServerKeys(chain, k.private)
    }

    val server: X509Certificate get() = keys.chain.first()

    companion object {
        const val PORT = 8843
        private const val ROOT = "root.der"

        /** The root's fingerprint for the phone app to show, or null before the server first ran. */
        fun rootFingerprint(paths: Paths): String? =
            runCatching { TlsCore.fingerprint(TlsCore.parse(File(paths.root, "https/$ROOT").readBytes())) }.getOrNull()
    }
}
