package dev.homedroid

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import java.net.Inet4Address
import java.net.NetworkInterface

/** Health of the phone itself, for the app screen and the dashboard. */
class Device(ctx: Context) {
    val batteryPercent: Int
    val batteryTempC: Float
    val charging: Boolean
    val ramFreeMb: Long
    val ramTotalMb: Long
    val storageFreeMb: Long
    val storageTotalMb: Long
    val ips: List<String> = localIps()
    val uptimeS = SystemClock.elapsedRealtime() / 1000
    val model = "${Build.MANUFACTURER} ${Build.MODEL}"
    val android = Build.VERSION.RELEASE

    init {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        batteryPercent = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        batteryTempC = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        charging = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val mem = ActivityManager.MemoryInfo()
        ApiCompat.systemService(ctx, ActivityManager::class.java)!!.getMemoryInfo(mem)
        ramFreeMb = mem.availMem shr 20
        ramTotalMb = mem.totalMem shr 20
        storageFreeMb = ctx.filesDir.freeSpace shr 20
        storageTotalMb = ctx.filesDir.totalSpace shr 20
    }

    val hot get() = batteryTempC >= 45f

    companion object {
        /** An address for another device on the LAN, rather than the first up interface. */
        fun dashboardIpv4(ctx: Context): String? {
            val links = runCatching {
                val connectivity = ApiCompat.systemService(ctx, ConnectivityManager::class.java)!!
                val active = if (Build.VERSION.SDK_INT >= 23) connectivity.activeNetwork else null
                connectivity.allNetworks.mapNotNull { network ->
                    val capabilities = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                        !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return@mapNotNull null
                    val addresses = connectivity.getLinkProperties(network)?.linkAddresses ?: return@mapNotNull null
                    DashboardAddressCore.LanLink(network == active, addresses.map { it.address })
                }
            }.getOrDefault(emptyList())
            // Keep addresses available for setups such as hotspots that may not appear in allNetworks.
            return DashboardAddressCore.preferredIpv4(links, ::localIps)
        }

        fun localIps(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
