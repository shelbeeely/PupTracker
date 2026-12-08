package com.puptracker.app.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import com.puptracker.app.MainActivity
import com.puptracker.app.system.ReminderScheduler
import com.puptracker.app.system.SoundAndHaptics
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.regex.Pattern

/**
 * Home-screen widgets: clicker, task list, and check-in buttons.
 */
object Widgets {
    const val PREFS = "pup_widgets"
    const val ACTION_CLICK = "com.puptracker.app.widget.CLICK"
    const val ACTION_DONE = "com.puptracker.app.widget.DONE"
    const val ACTION_CHECKIN = "com.puptracker.app.widget.CHECKIN"
    const val EXTRA_TASK = "task"
    const val EXTRA_COLOR = "color"
    const val EXTRA_HAND_IN = "widgetHandIn"
    val ID: Pattern = Pattern.compile("^[A-Za-z0-9_-]{1,64}$")
    private const val MAX_QUEUE = 200

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setData(c: Context, json: String) {
        try {
            JSONObject(json)
        } catch (_: JSONException) {
            return
        }
        prefs(c).edit().putString("data", json).apply()
        updateAll(c)
    }

    fun data(c: Context): JSONObject = try {
        JSONObject(prefs(c).getString("data", "{}") ?: "{}")
    } catch (_: JSONException) {
        JSONObject()
    }

    @Synchronized
    fun queue(c: Context, action: JSONObject) {
        try {
            val a = JSONArray(prefs(c).getString("queue", "[]") ?: "[]")
            if (a.length() >= MAX_QUEUE) return
            action.put("at", System.currentTimeMillis())
            a.put(action)
            prefs(c).edit().putString("queue", a.toString()).commit()
        } catch (_: JSONException) {
        }
    }

    @Synchronized
    fun take(c: Context): String {
        val s = prefs(c).getString("queue", "[]") ?: "[]"
        prefs(c).edit().remove("queue").commit()
        return s
    }

    @Synchronized
    fun queued(c: Context, type: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        try {
            val a = JSONArray(prefs(c).getString("queue", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i)
                if (o != null && type == o.optString("type")) out.add(o)
            }
        } catch (_: JSONException) {
        }
        return out
    }

    fun setResult(c: Context, kind: String?, text: String?) {
        if (kind == null || !kind.matches(Regex("^[a-z]{1,12}$"))) return
        prefs(c).edit()
            .putString("result_$kind", ReminderScheduler.trim(text ?: "", 80))
            .putLong("resultAt_$kind", System.currentTimeMillis())
            .apply()
        updateAll(c)
    }

    fun result(c: Context, kind: String, maxAgeMs: Long): String {
        val p = prefs(c)
        if (System.currentTimeMillis() - p.getLong("resultAt_$kind", 0L) > maxAgeMs) return ""
        return p.getString("result_$kind", "") ?: ""
    }

    fun updateAll(c: Context) {
        val m = AppWidgetManager.getInstance(c) ?: return
        ClickerWidget.update(c, m, m.getAppWidgetIds(ComponentName(c, ClickerWidget::class.java)))
        TasksWidget.update(c, m, m.getAppWidgetIds(ComponentName(c, TasksWidget::class.java)))
        CheckinWidget.update(c, m, m.getAppWidgetIds(ComponentName(c, CheckinWidget::class.java)))
    }

    fun any(c: Context): Boolean {
        val m = AppWidgetManager.getInstance(c) ?: return false
        return m.getAppWidgetIds(ComponentName(c, ClickerWidget::class.java)).isNotEmpty() ||
            m.getAppWidgetIds(ComponentName(c, TasksWidget::class.java)).isNotEmpty() ||
            m.getAppWidgetIds(ComponentName(c, CheckinWidget::class.java)).isNotEmpty()
    }

    fun broadcast(c: Context, action: String, widgetId: Int, part: String, extras: Intent?): PendingIntent {
        val i = Intent(c, WidgetTapReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("puptracker-widget://$widgetId/$part"))
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        if (extras != null) i.putExtras(extras)
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun openApp(c: Context, handIn: String?, part: String): PendingIntent {
        val i = Intent(c, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setData(Uri.parse("puptracker-widget://open/$part"))
        if (handIn != null) i.putExtra(EXTRA_HAND_IN, handIn)
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun buzz(c: Context) {
        SoundAndHaptics.buzz(c, 1)
    }

    fun clickSound(c: Context) {
        val d = data(c)
        val sound = d.optString("sound", "clicker")
        if (sound == "off") return
        val vol = d.optDouble("volume", 0.5).toFloat().coerceIn(0f, 1f)
        SoundAndHaptics.playSound(c, sound, vol)
    }
}
