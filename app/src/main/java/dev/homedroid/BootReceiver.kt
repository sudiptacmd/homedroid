package dev.homedroid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Brings the server back after a reboot or an app update, and keeps quiet-hours alarms armed. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED) {
            ServerSchedule.reschedule(ctx)
            return
        }
        if (action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        ServerSchedule.reschedule(ctx)
        val cfg = Config(ctx)
        val updated = action == Intent.ACTION_MY_PACKAGE_REPLACED && cfg.resumeAfterUpdate
        if (updated) cfg.resumeAfterUpdate = false
        if ((cfg.autostart || updated) && !ServerSchedule.shouldHoldServerAtBoot(ctx)) {
            ServerService.start(ctx)
        }
    }
}
