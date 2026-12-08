package com.puptracker.app.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.puptracker.app.data.PupRepository

/**
 * Restores and adjusts scheduled reminders after reboot, app update, time-zone change,
 * or exact-alarm permission change.
 */
class BootReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_EXACT_ALARM_CHANGED = "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == ACTION_EXACT_ALARM_CHANGED
        ) {
            ReminderScheduler.rescheduleAll(context)
            if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                LiveService.sync(context)
            }
            PupRepository.get(context).refreshStatus()
        }
    }
}
