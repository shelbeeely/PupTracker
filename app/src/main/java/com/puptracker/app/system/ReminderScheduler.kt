package com.puptracker.app.system

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import com.puptracker.app.core.ReminderSpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.TimeZone
import java.util.regex.Pattern

object ReminderScheduler {
    const val PREFS = "pup_reminders"
    private const val KEY_SET = "set"
    private const val KEY_SNOOZES = "snoozes"
    private const val KEY_SHOWN = "shown"
    private const val KEY_PENDING = "pending_actions"
    private const val KEY_TZ = "tz"
    val ID: Pattern = Pattern.compile("^[A-Za-z0-9_-]{1,64}$")
    const val MAX_REMINDERS = 200
    const val MAX_AHEAD_MS = 400L * 24 * 3600 * 1000
    const val SNOOZE_MS = 15 * 60 * 1000L

    private fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readArray(p: SharedPreferences, key: String): JSONArray =
        try {
            JSONArray(p.getString(key, "[]"))
        } catch (_: JSONException) {
            JSONArray()
        }

    fun trim(s: String?, max: Int): String {
        val cleaned = (s ?: "").replace(Regex("[\\p{Cntrl}]"), " ").trim()
        return if (cleaned.length > max) cleaned.substring(0, max) else cleaned
    }

    private fun clean(r: JSONObject?, now: Long): JSONObject? {
        if (r == null) return null
        val id = r.optString("id", "")
        val at = r.optLong("at", 0)
        if (!ID.matcher(id).matches() || at <= now || at > now + MAX_AHEAD_MS) return null
        return try {
            JSONObject().apply {
                put("id", id)
                put("at", at)
                put("title", trim(r.optString("title", "Pup Tracker"), 80))
                put("text", trim(r.optString("text", "You have a task due"), 160))
                val task = r.optString("task", id)
                put("task", if (ID.matcher(task).matches()) task else id)
                val kind = r.optString("kind", "")
                if (kind == "missed" || kind == "info") put("kind", kind)
                if (r.optBoolean("proof", false)) put("proof", true)
            }
        } catch (_: JSONException) {
            null
        }
    }

    @Synchronized
    fun replaceSpecs(c: Context, specs: List<ReminderSpec>, activeTaskIds: Set<String>?) {
        val arr = JSONArray()
        for (s in specs) {
            arr.put(JSONObject().apply {
                put("id", s.id)
                if (s.task.isNotEmpty()) put("task", s.task)
                if (s.kind.isNotEmpty()) put("kind", s.kind)
                if (s.proof) put("proof", true)
                put("at", s.at)
                put("title", s.title)
                put("text", s.text)
            })
        }
        replaceAll(c, arr, activeTaskIds)
    }

    @Synchronized
    fun replaceAll(c: Context, incoming: JSONArray, activeTaskIds: Set<String>?) {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val old = readArray(p, KEY_SET)
        val next = JSONArray()
        val nextIds = HashSet<String>()
        var i = 0
        while (i < incoming.length() && next.length() < MAX_REMINDERS) {
            val r = clean(incoming.optJSONObject(i), now)
            if (r != null && nextIds.add(r.optString("id"))) next.put(r)
            i++
        }
        for (idx in 0 until old.length()) {
            val id = old.optJSONObject(idx)?.optString("id") ?: ""
            if (!nextIds.contains(id)) cancelAlarm(c, "reminder", id)
        }
        for (idx in 0 until next.length()) {
            next.optJSONObject(idx)?.let { schedule(c, "reminder", it) }
        }
        p.edit()
            .putString(KEY_SET, next.toString())
            .putString(KEY_TZ, TimeZone.getDefault().id)
            .apply()

        if (activeTaskIds != null) {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val shown = readArray(p, KEY_SHOWN)
            val keepShown = JSONArray()
            for (idx in 0 until shown.length()) {
                val id = shown.optString(idx)
                if (activeTaskIds.contains(id)) keepShown.put(id)
                else nm?.cancel(notificationId(id))
            }
            val snoozes = readArray(p, KEY_SNOOZES)
            val keepSnoozes = JSONArray()
            for (idx in 0 until snoozes.length()) {
                val s = snoozes.optJSONObject(idx) ?: continue
                if (activeTaskIds.contains(s.optString("id")) && s.optLong("at") > now) keepSnoozes.put(s)
                else cancelAlarm(c, "snooze", s.optString("id"))
            }
            p.edit()
                .putString(KEY_SHOWN, keepShown.toString())
                .putString(KEY_SNOOZES, keepSnoozes.toString())
                .apply()
        }
    }

    @Synchronized
    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val current = TimeZone.getDefault()
        val storedId = p.getString(KEY_TZ, null)
        val stored = if (storedId == null) current else TimeZone.getTimeZone(storedId)
        val shift = storedId != null && storedId != current.id
        for (key in arrayOf(KEY_SET, KEY_SNOOZES)) {
            val isSet = KEY_SET == key
            val arr = readArray(p, key)
            val keep = JSONArray()
            for (i in 0 until arr.length()) {
                val src = arr.optJSONObject(i) ?: continue
                if (isSet && shift) {
                    try {
                        src.put("at", shiftWallClock(src.optLong("at"), stored, current))
                    } catch (_: JSONException) {
                    }
                }
                val r = clean(src, now) ?: continue
                keep.put(r)
                schedule(c, if (isSet) "reminder" else "snooze", r)
            }
            p.edit().putString(key, keep.toString()).apply()
        }
        p.edit().putString(KEY_TZ, current.id).apply()
    }

    fun shiftWallClock(at: Long, from: TimeZone, to: TimeZone): Long {
        val wall = at + from.getOffset(at)
        val guess = wall - to.getOffset(wall)
        return wall - to.getOffset(guess)
    }

    fun canUseExactAlarms(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = c.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        return am != null && am.canScheduleExactAlarms()
    }

    @Synchronized
    fun snooze(c: Context, id: String, title: String?, text: String?, proof: Boolean) {
        if (!ID.matcher(id).matches()) return
        try {
            val r = JSONObject().apply {
                put("id", id)
                put("at", System.currentTimeMillis() + SNOOZE_MS)
                if (proof) put("proof", true)
                put("title", trim(title, 80))
                put("text", trim(text, 160))
            }
            val p = prefs(c)
            val snoozes = readArray(p, KEY_SNOOZES)
            val keep = JSONArray()
            for (i in 0 until snoozes.length()) {
                val s = snoozes.optJSONObject(i)
                if (s != null && id != s.optString("id")) keep.put(s)
            }
            keep.put(r)
            p.edit().putString(KEY_SNOOZES, keep.toString()).apply()
            schedule(c, "snooze", r)
        } catch (_: JSONException) {
        }
    }

    @Synchronized
    fun markFired(c: Context, kind: String?, id: String, task: String) {
        val p = prefs(c)
        val key = if (kind == "snooze") KEY_SNOOZES else KEY_SET
        val arr = readArray(p, key)
        val keep = JSONArray()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i)
            if (r != null && id != r.optString("id")) keep.put(r)
        }
        val shown = readArray(p, KEY_SHOWN)
        var present = false
        for (i in 0 until shown.length()) if (task == shown.optString(i)) present = true
        if (!present && shown.length() < 500) shown.put(task)
        p.edit()
            .putString(key, keep.toString())
            .putString(KEY_SHOWN, shown.toString())
            .apply()
    }

    @Synchronized
    fun queueAction(c: Context, type: String, id: String) {
        try {
            val p = prefs(c)
            val arr = readArray(p, KEY_PENDING)
            if (arr.length() >= 100) return
            val a = JSONObject().apply {
                put("type", type)
                put("taskId", id)
                put("at", System.currentTimeMillis())
            }
            arr.put(a)
            p.edit().putString(KEY_PENDING, arr.toString()).commit()
        } catch (_: JSONException) {
        }
    }

    @Synchronized
    fun takeActions(c: Context): String {
        val p = prefs(c)
        val s = readArray(p, KEY_PENDING).toString()
        p.edit().remove(KEY_PENDING).commit()
        return s
    }

    fun notificationId(taskId: String): Int = ("task:$taskId").hashCode()

    fun uri(kind: String, id: String): Uri = Uri.parse("puptracker://$kind/$id")

    private fun pending(c: Context, kind: String, r: JSONObject, extraFlags: Int): PendingIntent {
        val i = Intent(c, ReminderReceiver::class.java)
            .setData(uri(kind, r.optString("id")))
            .putExtra("kind", kind)
            .putExtra("taskId", r.optString("id"))
            .putExtra("task", r.optString("task", r.optString("id")))
            .putExtra("reminderKind", r.optString("kind", ""))
            .putExtra("proof", r.optBoolean("proof", false))
            .putExtra("title", r.optString("title"))
            .putExtra("text", r.optString("text"))
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE or extraFlags)
    }

    private fun schedule(c: Context, kind: String, r: JSONObject) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pending(c, kind, r, PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            if (canUseExactAlarms(c)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.optLong("at"), pi)
                return
            }
        } catch (_: SecurityException) {
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.optLong("at"), pi)
    }

    private fun cancelAlarm(c: Context, kind: String, id: String) {
        val i = Intent(c, ReminderReceiver::class.java).setData(uri(kind, id))
        val pi = PendingIntent.getBroadcast(
            c, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        ) ?: return
        val am = c.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        am?.cancel(pi)
        pi.cancel()
    }
}
