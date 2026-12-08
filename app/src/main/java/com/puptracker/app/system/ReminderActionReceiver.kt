package com.puptracker.app.system

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.puptracker.app.data.PupRepository

/**
 * Handles the "Done" and "Snooze" action buttons on reminder notifications.
 */
class ReminderActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_DONE = "com.puptracker.app.action.DONE"
        const val ACTION_SNOOZE = "com.puptracker.app.action.SNOOZE"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val taskId = intent?.getStringExtra("taskId") ?: return
        if (!ReminderScheduler.ID.matcher(taskId).matches()) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(ReminderScheduler.notificationId(taskId))
        when (intent.action) {
            ACTION_DONE -> {
                ReminderScheduler.queueAction(context, "complete", taskId)
                val pending = goAsync()
                PupRepository.get(context).processPendingNotificationActionsAndSync {
                    pending.finish()
                }
            }
            ACTION_SNOOZE -> {
                ReminderScheduler.snooze(
                    context,
                    taskId,
                    intent.getStringExtra("title"),
                    intent.getStringExtra("text"),
                    intent.getBooleanExtra("proof", false)
                )
            }
        }
    }
}
