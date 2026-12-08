package com.puptracker.app.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import com.puptracker.app.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * The clicker on the home screen: one tap clicks the selected partner.
 */
class ClickerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, appWidgetManager, appWidgetIds)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val e = Widgets.prefs(context).edit()
        for (id in appWidgetIds) e.remove("target_$id")
        e.apply()
    }

    companion object {
        fun targets(c: Context): JSONArray =
            Widgets.data(c).optJSONArray("targets") ?: JSONArray()

        fun canClick(c: Context, peer: String): Boolean {
            val a = targets(c)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i)
                if (o != null && peer == o.optString("id")) return true
            }
            return false
        }

        fun target(c: Context, widgetId: Int): JSONObject? {
            val a = targets(c)
            val want = Widgets.prefs(c).getString("target_$widgetId", "") ?: ""
            var first: JSONObject? = null
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (first == null) first = o
                if (want == o.optString("id")) return o
            }
            return first
        }

        fun pick(c: Context, widgetId: Int, peer: String) {
            Widgets.prefs(c).edit().putString("target_$widgetId", peer).apply()
        }

        fun update(c: Context, m: AppWidgetManager, ids: IntArray?) {
            if (ids == null || ids.isEmpty()) return
            val d = Widgets.data(c)
            val ready = d.has("v")
            val many = targets(c).length()
            val result = Widgets.result(c, "click", 90_000L)
            val waiting = Widgets.queued(c, "click")
            for (id in ids) {
                val v = RemoteViews(c.packageName, R.layout.widget_clicker)
                val t = target(c, id)
                if (t == null) {
                    val open = Widgets.openApp(c, null, "clicker-$id")
                    v.setTextViewText(R.id.w_name, if (ready) "Nobody to click" else "Pup Tracker")
                    v.setTextViewText(
                        R.id.w_status,
                        if (ready) "The organizer clicks their participant. Pair, or pick the organizer role." else "Open the app once to set up."
                    )
                    v.setOnClickPendingIntent(R.id.w_paw, open)
                    v.setOnClickPendingIntent(R.id.w_name, open)
                } else {
                    val peer = t.optString("id")
                    val n = waiting.count { peer == it.optString("peer") }
                    v.setTextViewText(R.id.w_name, t.optString("name", "Partner") + if (many > 1) " ▾" else "")
                    v.setTextViewText(
                        R.id.w_status,
                        when {
                            n > 0 -> "🔔 ×$n"
                            result.isNotEmpty() -> result
                            else -> "Tap the paw to click"
                        }
                    )
                    v.setOnClickPendingIntent(
                        R.id.w_paw,
                        Widgets.broadcast(c, Widgets.ACTION_CLICK, id, "paw/$peer", Intent().putExtra("peer", peer))
                    )
                    val pick = Intent(c, WidgetPickActivity::class.java)
                        .setData(Uri.parse("puptracker-widget://$id/pick"))
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    v.setOnClickPendingIntent(
                        R.id.w_name,
                        PendingIntent.getActivity(c, 0, pick, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    )
                }
                m.updateAppWidget(id, v)
            }
        }
    }
}
