package dev.homedroid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives quiet-hours transition alarms from [AlarmManager] and delegates to [ServerSchedule]. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ServerSchedule.ACTION_TRANSITION) return
        val action = intent.getStringExtra(ServerSchedule.EXTRA_ACTION)
        val at = intent.getLongExtra(ServerSchedule.EXTRA_AT, 0L)
        ServerSchedule.handleAlarm(ctx, action, at)
    }
}
