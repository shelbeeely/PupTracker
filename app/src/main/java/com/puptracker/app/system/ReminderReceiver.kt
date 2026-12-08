package com.puptracker.app.system

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import com.puptracker.app.MainActivity
import com.puptracker.app.R

class ReminderReceiver : BroadcastReceiver() {
    companion object {
        const val CHANNEL_ID = "pup_task_reminders"

        fun ensureChannel(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = c.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(
                CHANNEL_ID,
                c.getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = c.getString(R.string.channel_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
            nm.createNotificationChannel(ch)
        }

        fun canNotify(c: Context): Boolean {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
            if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) return false
            return Build.VERSION.SDK_INT < 33 ||
                c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        }

        @Suppress("DEPRECATION")
        fun builder(c: Context): Notification.Builder =
            if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CHANNEL_ID) else Notification.Builder(c)

        fun isCheckin(id: String?): Boolean = id != null && id.startsWith("checkin-")
    }

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getStringExtra("taskId") ?: return
        val kind = intent.getStringExtra("kind")
        if (!ReminderScheduler.ID.matcher(taskId).matches()) return
        var task = intent.getStringExtra("task")
        if (task == null || !ReminderScheduler.ID.matcher(task).matches()) task = taskId
        val reminderKind = intent.getStringExtra("reminderKind")
        val missed = "missed" == reminderKind
        val info = "info" == reminderKind
        val proof = intent.getBooleanExtra("proof", false)
        ReminderScheduler.markFired(context, kind, taskId, task)
        if (!canNotify(context)) return
        ensureChannel(context)

        var title = ReminderScheduler.trim(intent.getStringExtra("title"), 80)
        var text = ReminderScheduler.trim(intent.getStringExtra("text"), 160)
        if (title.isEmpty()) title = context.getString(R.string.app_name)
        if (text.isEmpty()) text = context.getString(R.string.generic_reminder)

        val open = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val content = PendingIntent.getActivity(
            context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val publicVersion = builder(context)
            .setSmallIcon(R.drawable.ic_stat_paw)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.generic_reminder))
            .build()

        val nb = builder(context)
            .setSmallIcon(R.drawable.ic_stat_paw)
            .setColor(0xFFE6A4EF.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setContentIntent(content)

        if (info) {
            // Informative alert only
        } else if (!missed) {
            if (!isCheckin(task) && !proof) {
                nb.addAction(
                    action(context, ReminderActionReceiver.ACTION_DONE, task, title, text, proof, R.string.action_done)
                )
            }
            nb.addAction(
                action(context, ReminderActionReceiver.ACTION_SNOOZE, task, title, text, proof, R.string.action_snooze)
            )
        } else {
            nb.setCategory(Notification.CATEGORY_STATUS)
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        try {
            nm?.notify(ReminderScheduler.notificationId(task), nb.build())
        } catch (_: SecurityException) {
        }
    }

    private fun action(
        c: Context,
        act: String,
        taskId: String,
        title: String,
        text: String,
        proof: Boolean,
        label: Int
    ): Notification.Action {
        val i = Intent(c, ReminderActionReceiver::class.java)
            .setAction(act)
            .setData(ReminderScheduler.uri(if (act.endsWith("DONE")) "done" else "snoozeaction", taskId))
            .putExtra("taskId", taskId)
            .putExtra("title", title)
            .putExtra("text", text)
            .putExtra("proof", proof)
        val pi = PendingIntent.getBroadcast(
            c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(
            Icon.createWithResource(c, R.drawable.ic_stat_paw),
            c.getString(label),
            pi
        ).build()
    }
}
