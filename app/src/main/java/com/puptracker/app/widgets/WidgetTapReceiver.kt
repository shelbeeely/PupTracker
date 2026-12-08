package com.puptracker.app.widgets

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.puptracker.app.data.PupRepository
import org.json.JSONException
import org.json.JSONObject

/**
 * Handles taps on home-screen widgets without spinning up an Activity or WebView.
 */
class WidgetTapReceiver : BroadcastReceiver() {
    companion object {
        const val CONFIRM_MS = 5000L
        private val main = Handler(Looper.getMainLooper())
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val c = context.applicationContext
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val a = JSONObject()
        try {
            when (action) {
                Widgets.ACTION_CLICK -> {
                    val peer = intent.getStringExtra("peer")
                    if (peer == null || !Widgets.ID.matcher(peer).matches() || !ClickerWidget.canClick(c, peer)) {
                        Widgets.updateAll(c)
                        return
                    }
                    a.put("type", "click").put("peer", peer)
                    Widgets.clickSound(c)
                    Widgets.buzz(c)
                }
                Widgets.ACTION_DONE -> {
                    val task = intent.getStringExtra(Widgets.EXTRA_TASK)
                    if (task == null || !Widgets.ID.matcher(task).matches()) return
                    if (!TasksWidget.confirm(c, widgetId, task)) {
                        TasksWidget.update(c, AppWidgetManager.getInstance(c), intArrayOf(widgetId))
                        main.postDelayed({ TasksWidget.disarm(c, widgetId, task) }, CONFIRM_MS + 200L)
                        return
                    }
                    a.put("type", "complete").put("taskId", task)
                    Widgets.buzz(c)
                }
                Widgets.ACTION_CHECKIN -> {
                    val color = intent.getStringExtra(Widgets.EXTRA_COLOR)
                    if (color != "green" && color != "yellow" && color != "red") return
                    a.put("type", "checkin").put("color", color)
                    Widgets.buzz(c)
                }
                else -> return
            }
        } catch (_: JSONException) {
            return
        }
        Widgets.queue(c, a)
        Widgets.updateAll(c)
        val pending = goAsync()
        PupRepository.get(c).processWidgetQueueAndSyncAsync {
            pending.finish()
        }
    }
}
