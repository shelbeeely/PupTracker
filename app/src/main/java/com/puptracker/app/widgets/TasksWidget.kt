package com.puptracker.app.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import com.puptracker.app.R
import org.json.JSONArray
import java.util.Date

/**
 * "Up next" widget: next open tasks and today's routine steps with double-tap confirmation.
 */
class TasksWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, appWidgetManager, appWidgetIds)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val e = Widgets.prefs(context).edit()
        for (id in appWidgetIds) e.remove("arm_$id").remove("armAt_$id")
        e.apply()
    }

    companion object {
        const val ROWS = 4
        private val ROW = intArrayOf(R.id.w_row0, R.id.w_row1, R.id.w_row2, R.id.w_row3)
        private val TITLE = intArrayOf(R.id.w_title0, R.id.w_title1, R.id.w_title2, R.id.w_title3)
        private val META = intArrayOf(R.id.w_meta0, R.id.w_meta1, R.id.w_meta2, R.id.w_meta3)
        private val BTN = intArrayOf(R.id.w_btn0, R.id.w_btn1, R.id.w_btn2, R.id.w_btn3)

        @Synchronized
        fun confirm(c: Context, widgetId: Int, task: String): Boolean {
            val p = Widgets.prefs(c)
            val now = System.currentTimeMillis()
            val yes = task == p.getString("arm_$widgetId", "") &&
                now - p.getLong("armAt_$widgetId", 0L) < WidgetTapReceiver.CONFIRM_MS
            if (yes) {
                p.edit().remove("arm_$widgetId").remove("armAt_$widgetId").apply()
            } else {
                p.edit().putString("arm_$widgetId", task).putLong("armAt_$widgetId", now).apply()
            }
            return yes
        }

        @Synchronized
        fun disarm(c: Context, widgetId: Int, task: String) {
            val p = Widgets.prefs(c)
            if (task == p.getString("arm_$widgetId", "") &&
                System.currentTimeMillis() - p.getLong("armAt_$widgetId", 0L) >= WidgetTapReceiver.CONFIRM_MS
            ) {
                p.edit().remove("arm_$widgetId").remove("armAt_$widgetId").apply()
                update(c, AppWidgetManager.getInstance(c), intArrayOf(widgetId))
            }
        }

        private fun armed(c: Context, widgetId: Int): String {
            val p = Widgets.prefs(c)
            return if (System.currentTimeMillis() - p.getLong("armAt_$widgetId", 0L) < WidgetTapReceiver.CONFIRM_MS) {
                p.getString("arm_$widgetId", "") ?: ""
            } else ""
        }

        fun dueLabel(c: Context, due: Long, now: Long): String {
            if (due <= 0L) return ""
            val time = DateFormat.getTimeFormat(c).format(Date(due))
            if (DateUtils.isToday(due)) return (if (due < now) "Late · " else "Today ") + time
            if (due < now) return "Late"
            if (DateUtils.isToday(due - DateUtils.DAY_IN_MILLIS)) return "Tomorrow $time"
            return DateUtils.formatDateTime(
                c,
                due,
                DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME
            )
        }

        fun update(c: Context, m: AppWidgetManager, ids: IntArray?) {
            if (ids == null || ids.isEmpty()) return
            val d = Widgets.data(c)
            val ready = d.has("v")
            val tasks = d.optJSONArray("tasks") ?: JSONArray()
            val finishing = HashSet<String>()
            for (o in Widgets.queued(c, "complete")) finishing.add(o.optString("taskId"))
            val result = Widgets.result(c, "task", 90_000L)
            val now = System.currentTimeMillis()
            for (id in ids) {
                val v = RemoteViews(c.packageName, R.layout.widget_tasks)
                v.setOnClickPendingIntent(R.id.w_head, Widgets.openApp(c, null, "tasks-$id"))
                val arm = armed(c, id)
                var row = 0
                var left = 0
                for (i in 0 until tasks.length()) {
                    val t = tasks.optJSONObject(i) ?: continue
                    val tid = t.optString("id")
                    if (finishing.contains(tid)) continue
                    if (row >= ROWS) {
                        left++
                        continue
                    }
                    v.setViewVisibility(ROW[row], View.VISIBLE)
                    val routine = t.optString("routine", "")
                    v.setTextViewText(TITLE[row], (if (routine.isEmpty()) "" else "🔁 ") + t.optString("title", "Task"))
                    val meta = StringBuilder(dueLabel(c, t.optLong("due", 0L), now))
                    val pts = t.optInt("points", 0)
                    if (pts != 0) meta.append(if (meta.isNotEmpty()) " · " else "").append(if (pts > 0) "+" else "").append(pts).append(" pts")
                    if (routine.isNotEmpty()) meta.append(if (meta.isNotEmpty()) " · " else "").append(routine)
                    val who = t.optString("who", "")
                    if (who.isNotEmpty()) meta.append(if (meta.isNotEmpty()) " · " else "").append("with ").append(who)
                    v.setTextViewText(META[row], meta.toString())
                    v.setTextColor(META[row], if (meta.indexOf("Late") == 0) 0xFFFFC0C6.toInt() else 0xFFC4B4D1.toInt())
                    when {
                        t.optInt("waiting", 0) == 1 -> {
                            v.setTextViewText(BTN[row], "⏳")
                            v.setOnClickPendingIntent(BTN[row], Widgets.openApp(c, null, "wait-$id-$row"))
                        }
                        t.optInt("proof", 0) == 1 -> {
                            v.setTextViewText(BTN[row], "📷")
                            v.setOnClickPendingIntent(BTN[row], Widgets.openApp(c, tid, "handin-$id-$row"))
                        }
                        else -> {
                            v.setTextViewText(BTN[row], if (tid == arm) "Sure? ✓" else "✓")
                            v.setOnClickPendingIntent(
                                BTN[row],
                                Widgets.broadcast(c, Widgets.ACTION_DONE, id, "done/$row", Intent().putExtra(Widgets.EXTRA_TASK, tid))
                            )
                        }
                    }
                    v.setOnClickPendingIntent(ROW[row], Widgets.openApp(c, null, "row-$id-$row"))
                    row++
                }
                for (r in row until ROWS) v.setViewVisibility(ROW[r], View.GONE)
                left += d.optInt("more", 0).coerceAtLeast(0)
                val empty = row == 0
                v.setViewVisibility(R.id.w_empty, if (empty) View.VISIBLE else View.GONE)
                if (empty) {
                    v.setTextViewText(
                        R.id.w_empty,
                        if (ready) "Nothing to do right now. Great job! 🐾" else "Open Pup Tracker once to set up this widget."
                    )
                }
                v.setTextViewText(R.id.w_head, "🐾 Up next" + if (left > 0) "  ·  $left more" else "")
                val status = when {
                    finishing.isNotEmpty() -> "Finishing…"
                    arm.isNotEmpty() -> "Tap ✓ again to finish it"
                    else -> result
                }
                v.setViewVisibility(R.id.w_status, if (status.isEmpty()) View.GONE else View.VISIBLE)
                v.setTextViewText(R.id.w_status, status)
                m.updateAppWidget(id, v)
            }
        }
    }
}
