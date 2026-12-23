package dev.homedroid

import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.os.Build
import android.content.pm.PackageManager

/**
 * Android 5 (API 21) compatibility shim: every framework call the app makes that Lollipop
 * doesn't have goes through here, so the rest of the code reads like it always did.
 */
object ApiCompat {

    /** [Context.startForegroundService], which API 21 doesn't have: plain [Context.startService] there. */
    fun serviceStart(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
    }

    /** [PendingIntent.FLAG_IMMUTABLE] on API 23+, or 0 on older releases. */
    fun immutableFlag(): Int = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0

    /**
     * [android.os.PowerManager.isIgnoringBatteryOptimizations], which only exists since API 23.
     * Lollipop (API 21/22) has no Doze battery optimizations at all, so there is nothing to
     * ignore there and the answer is always true. Calling the method directly on those
     * releases throws NoSuchMethodError.
     */
    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 23) {
            return (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
        }
        return true
    }

    /**
     * [Context.getSystemService] by class, which only exists since API 23. On older releases the
     * class is mapped to its service name; services Lollipop doesn't have (biometrics) return null.
     */
    @Suppress("DEPRECATION")
    fun <T : Any> systemService(ctx: Context, cls: Class<T>): T? {
        if (Build.VERSION.SDK_INT >= 23) return ctx.getSystemService(cls)
        val name = when (cls) {
            android.app.NotificationManager::class.java -> Context.NOTIFICATION_SERVICE
            android.os.PowerManager::class.java -> Context.POWER_SERVICE
            android.net.ConnectivityManager::class.java -> Context.CONNECTIVITY_SERVICE
            android.app.ActivityManager::class.java -> Context.ACTIVITY_SERVICE
            android.app.AlarmManager::class.java -> Context.ALARM_SERVICE
            android.app.KeyguardManager::class.java -> Context.KEYGUARD_SERVICE
            android.view.accessibility.AccessibilityManager::class.java -> Context.ACCESSIBILITY_SERVICE
            android.hardware.camera2.CameraManager::class.java -> "camera"
            android.net.nsd.NsdManager::class.java -> "servicediscovery"
            android.view.WindowManager::class.java -> Context.WINDOW_SERVICE
            android.view.LayoutInflater::class.java -> Context.LAYOUT_INFLATER_SERVICE
            android.view.inputmethod.InputMethodManager::class.java -> Context.INPUT_METHOD_SERVICE
            android.hardware.SensorManager::class.java -> Context.SENSOR_SERVICE
            android.media.AudioManager::class.java -> Context.AUDIO_SERVICE
            android.net.wifi.WifiManager::class.java -> Context.WIFI_SERVICE
            // WIFI_P2P_SERVICE constant only exists on API 29+; the name works everywhere.
            android.net.wifi.p2p.WifiP2pManager::class.java -> "wifi_p2p"
            android.telephony.TelephonyManager::class.java -> Context.TELEPHONY_SERVICE
            android.app.DownloadManager::class.java -> Context.DOWNLOAD_SERVICE
            android.content.ClipboardManager::class.java -> Context.CLIPBOARD_SERVICE
            android.os.storage.StorageManager::class.java -> "storage"
            android.os.Vibrator::class.java -> Context.VIBRATOR_SERVICE
            android.location.LocationManager::class.java -> Context.LOCATION_SERVICE
            else -> return null
        }
        return ctx.getSystemService(name) as T?
    }

    /** [Context.checkSelfPermission], which only exists since API 23. */
    fun hasPermission(ctx: Context, perm: String): Boolean {
        if (Build.VERSION.SDK_INT >= 23) return ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        return ctx.checkPermission(perm, android.os.Process.myPid(), android.os.Process.myUid()) == PackageManager.PERMISSION_GRANTED
    }

    /** [Activity.requestPermissions] only exists since API 23; Lollipop apps grant at install time. */
    fun requestPermissions(activity: android.app.Activity, perms: Array<String>, code: Int) {
        if (Build.VERSION.SDK_INT >= 23) activity.requestPermissions(perms, code)
    }

    /** [Notification.Builder] with the channel argument only on API 26+. */
    @Suppress("DEPRECATION")
    fun notificationBuilder(ctx: Context, channel: String): android.app.Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, channel) else android.app.Notification.Builder(ctx)

    /** [Notification.Action.Builder] with an [android.graphics.drawable.Icon] since API 23; the icon id before that. */
    fun actionBuilder(title: String, intent: android.app.PendingIntent): android.app.Notification.Action.Builder =
        if (Build.VERSION.SDK_INT >= 23) android.app.Notification.Action.Builder(null, title, intent)
        else android.app.Notification.Action.Builder(0, title, intent)

    /** [Process.isAlive] only exists since API 24. */
    fun isAlive(p: Process): Boolean =
        if (Build.VERSION.SDK_INT >= 24) p.isAlive
        else try { p.exitValue(); false } catch (_: IllegalThreadStateException) { true }

    /** [Process.waitFor] with a timeout only exists since API 26. */
    fun waitFor(p: Process, millis: Long): Boolean {
        if (Build.VERSION.SDK_INT >= 26) return p.waitFor(millis, java.util.concurrent.TimeUnit.MILLISECONDS)
        val deadline = System.currentTimeMillis() + millis
        while (true) {
            if (!isAlive(p)) return false
            if (System.currentTimeMillis() >= deadline) return true
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return true
            }
        }
    }

    /** [Process.destroyForcibly] only exists since API 24. */
    fun kill(p: Process) {
        if (Build.VERSION.SDK_INT >= 24) p.destroyForcibly() else p.destroy()
    }

    /**
     * Android 5 supports TLS 1.2 but never enables it by default, so every HTTPS connection
     * (the Alpine mini-rootfs download, module installs) fails its handshake unless the
     * default socket factory turns it on. No-op from API 22, where TLS 1.2 is on by default.
     */
    fun enableTls12() {
        if (Build.VERSION.SDK_INT >= 22) return
        try {
            val sc = javax.net.ssl.SSLContext.getInstance("TLSv1.2")
            sc.init(null, null, null)
            val delegate = sc.socketFactory
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(object : javax.net.ssl.SSLSocketFactory() {
                private fun java.net.Socket.enable(): java.net.Socket {
                    (this as? javax.net.ssl.SSLSocket)?.enabledProtocols = supportedProtocols
                    return this
                }
                override fun getDefaultCipherSuites() = delegate.defaultCipherSuites
                override fun getSupportedCipherSuites() = delegate.supportedCipherSuites
                override fun createSocket(s: java.net.Socket, host: String, port: Int, autoClose: Boolean) =
                    delegate.createSocket(s, host, port, autoClose).enable()
                override fun createSocket(host: String, port: Int) = delegate.createSocket(host, port).enable()
                override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int) =
                    delegate.createSocket(host, port, localHost, localPort).enable()
                override fun createSocket(host: java.net.InetAddress, port: Int) = delegate.createSocket(host, port).enable()
                override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int) =
                    delegate.createSocket(address, port, localAddress, localPort).enable()
            })
        } catch (_: Exception) {
        }
    }
}
