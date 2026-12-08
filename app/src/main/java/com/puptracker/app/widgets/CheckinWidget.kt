package com.puptracker.app.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.puptracker.app.R

/**
 * Green, yellow, or red check-in widget in one tap. Red pauses everything.
 */
class CheckinWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        fun update(c: Context, m: AppWidgetManager, ids: IntArray?) {
            if (ids == null || ids.isEmpty()) return
            val ready = Widgets.data(c).has("v")
            val result = Widgets.result(c, "checkin", 10 * 60_000L)
            var sending = ""
            for (o in Widgets.queued(c, "checkin")) sending = o.optString("color")
            val btn = intArrayOf(R.id.w_green, R.id.w_yellow, R.id.w_red)
            val color = arrayOf("green", "yellow", "red")
            for (id in ids) {
                val v = RemoteViews(c.packageName, R.layout.widget_checkin)
                for (i in 0 until 3) {
                    v.setOnClickPendingIntent(
                        btn[i],
                        if (ready) {
                            Widgets.broadcast(
                                c,
                                Widgets.ACTION_CHECKIN,
                                id,
                                color[i],
                                Intent().putExtra(Widgets.EXTRA_COLOR, color[i])
                            )
                        } else {
                            Widgets.openApp(c, null, "checkin-$id")
                        }
                    )
                }
                v.setTextViewText(
                    R.id.w_status,
                    when {
                        !ready -> "Open Pup Tracker once to set up."
                        sending.isNotEmpty() -> "Sending $sending…"
                        result.isNotEmpty() -> result
                        else -> "How are you? One tap checks in."
                    }
                )
                m.updateAppWidget(id, v)
            }
        }
    }
}
