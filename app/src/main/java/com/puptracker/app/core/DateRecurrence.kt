package com.puptracker.app.core

import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

data class CivilDateTime(val y: Int, val m: Int, val d: Int, val h: Int, val mi: Int)
data class CivilDate(val y: Int, val m: Int, val d: Int)

object CoreHelpers {
    private val secureRandom = SecureRandom()
    private val CONTROL_CHARS_RE = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

    fun cleanText(value: Any?, max: Int): String {
        if (value == null) return ""
        return value.toString()
            .replace(CONTROL_CHARS_RE, "")
            .trim()
            .take(max)
    }

    fun clampInt(value: Number?, lo: Int, hi: Int, defaultVal: Int): Int {
        if (value == null) return defaultVal
        val d = value.toDouble()
        if (!d.isFinite()) return defaultVal
        return d.roundToInt().coerceIn(lo, hi)
    }

    fun randomHex(bytes: Int): String {
        val buf = ByteArray(bytes)
        secureRandom.nextBytes(buf)
        return buildString(bytes * 2) {
            for (b in buf) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    fun newId(prefix: String = "x"): String {
        val ts = System.currentTimeMillis().toString(36)
        return "${prefix.ifEmpty { "x" }}-$ts${randomHex(8)}"
    }

    fun partId(prefix: String): String = prefix + randomHex(3)
}

object DateRecurrence {
    private val UTC_TZ = TimeZone.getTimeZone("UTC")
    private val DAY_NAMES = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

    fun daysInMonth(year: Int, month: Int): Int {
        val cal = GregorianCalendar(UTC_TZ).apply {
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        return cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    fun parseLocal(str: String?): CivilDateTime? {
        if (str == null) return null
        val m = PupConstants.LOCAL_RE.matchEntire(str) ?: return null
        val y = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        val d = m.groupValues[3].toIntOrNull() ?: return null
        val h = m.groupValues[4].toIntOrNull() ?: return null
        val mi = m.groupValues[5].toIntOrNull() ?: return null
        if (y < 1970 || y > 9999 || mo < 1 || mo > 12 || d < 1 || d > daysInMonth(y, mo) || h > 23 || mi > 59) {
            return null
        }
        return CivilDateTime(y, mo, d, h, mi)
    }

    fun parseDateKey(str: String?): CivilDate? {
        if (str == null) return null
        val m = PupConstants.DATE_RE.matchEntire(str) ?: return null
        val y = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        val d = m.groupValues[3].toIntOrNull() ?: return null
        if (y < 1970 || y > 9999 || mo < 1 || mo > 12 || d < 1 || d > daysInMonth(y, mo)) {
            return null
        }
        return CivilDate(y, mo, d)
    }

    fun toMillis(str: String?): Long? {
        val p = parseLocal(str) ?: return null
        val cal = GregorianCalendar().apply {
            clear()
            set(p.y, p.m - 1, p.d, p.h, p.mi, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun formatLocal(ms: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        return String.format(
            Locale.US,
            "%04d-%02d-%02dT%02d:%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE)
        )
    }

    fun civilToString(c: CivilDate, h: Int, mi: Int): String =
        String.format(Locale.US, "%04d-%02d-%02dT%02d:%02d", c.y, c.m, c.d, h, mi)

    fun dateKey(ms: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun civilKey(c: CivilDate): String =
        String.format(Locale.US, "%04d-%02d-%02d", c.y, c.m, c.d)

    fun civilKey(c: CivilDateTime): String =
        String.format(Locale.US, "%04d-%02d-%02d", c.y, c.m, c.d)

    fun addDays(c: CivilDate, n: Int): CivilDate {
        val cal = GregorianCalendar(UTC_TZ).apply {
            clear()
            set(c.y, c.m - 1, c.d, 0, 0, 0)
            add(Calendar.DAY_OF_MONTH, n)
        }
        return CivilDate(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    }

    /** 0 = Sunday .. 6 = Saturday */
    fun weekday(c: CivilDate): Int {
        val cal = GregorianCalendar(UTC_TZ).apply {
            clear()
            set(c.y, c.m - 1, c.d, 0, 0, 0)
        }
        return cal.get(Calendar.DAY_OF_WEEK) - 1
    }

    fun weekday(c: CivilDateTime): Int = weekday(CivilDate(c.y, c.m, c.d))

    fun dayNumber(c: CivilDate): Long {
        val cal = GregorianCalendar(UTC_TZ).apply {
            clear()
            set(c.y, c.m - 1, c.d, 0, 0, 0)
        }
        return Math.floorDiv(cal.timeInMillis, PupConstants.DAY_MS)
    }

    fun addMonths(c: CivilDate, n: Int, anchorDay: Int): CivilDate {
        val total = c.y * 12 + (c.m - 1) + n
        val y = Math.floorDiv(total, 12)
        val m = Math.floorMod(total, 12) + 1
        return CivilDate(y, m, minOf(anchorDay, daysInMonth(y, m)))
    }

    fun cmpCivil(a: CivilDate, b: CivilDate): Long = dayNumber(a) - dayNumber(b)

    fun parseHHMM(str: String?): Int? {
        val m = PupConstants.HHMM_RE.matchEntire(str ?: "") ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val mi = m.groupValues[2].toIntOrNull() ?: return null
        return h * 60 + mi
    }

    fun defaultRepeat(freq: String?, due: String?): RepeatRule {
        val p = parseLocal(due)
        val start = p?.let { civilKey(it) } ?: ""
        val cleanFreq = if (freq != null && freq in PupConstants.REPEAT_FREQS) freq else "none"
        val days = if (cleanFreq == "weekly" && p != null) listOf(weekday(p)) else emptyList()
        return RepeatRule(freq = cleanFreq, interval = 1, days = days, until = "", start = start)
    }

    fun nextDue(task: PupTask?, afterMs: Long?): String? {
        val rule = task?.repeat ?: return null
        val cur = parseLocal(task.due) ?: return null
        if (rule.freq == "none") return null
        val until = if (rule.until.isNotEmpty()) parseDateKey(rule.until) else null
        val start = parseDateKey(rule.start) ?: CivilDate(cur.y, cur.m, cur.d)
        val interval = maxOf(1, rule.interval)
        val anchorDay = start.d
        val after = afterMs ?: Long.MIN_VALUE
        var c = CivilDate(cur.y, cur.m, cur.d)

        for (i in 1..5000) {
            c = when (rule.freq) {
                "daily" -> addDays(c, interval)
                "weekdays" -> {
                    var next = c
                    do {
                        next = addDays(next, 1)
                    } while (weekday(next) == 0 || weekday(next) == 6)
                    next
                }
                "monthly" -> addMonths(CivilDate(cur.y, cur.m, 1), interval * i, anchorDay)
                "weekly" -> {
                    val days = if (rule.days.isNotEmpty()) rule.days else listOf(weekday(start))
                    val startWeek = dayNumber(addDays(start, -weekday(start)))
                    var next = c
                    while (true) {
                        next = addDays(next, 1)
                        val week = Math.floorDiv(dayNumber(next) - weekday(next) - startWeek, 7L)
                        if (weekday(next) in days && Math.floorMod(week, interval.toLong()) == 0L) break
                    }
                    next
                }
                else -> return null
            }
            if (until != null && cmpCivil(c, until) > 0) return null
            val str = civilToString(c, cur.h, cur.mi)
            val ms = toMillis(str)
            if (ms != null && ms > after) return str
        }
        return null
    }

    fun repeatLabel(rule: RepeatRule?): String {
        if (rule == null || rule.freq == "none") return ""
        val n = maxOf(1, rule.interval)
        return when (rule.freq) {
            "daily" -> if (n == 1) "Daily" else "Every $n days"
            "weekdays" -> "Weekdays"
            "weekly" -> {
                val days = rule.days.filter { it in 0..6 }.joinToString(", ") { DAY_NAMES[it] }
                val base = if (n == 1) "Weekly" else "Every $n weeks"
                if (days.isNotEmpty()) "$base · $days" else base
            }
            "monthly" -> if (n == 1) "Monthly" else "Every $n months"
            else -> ""
        }
    }

    fun describeLead(min: Int): String {
        if (min < 60) return "in $min min"
        if (min < 1440) {
            val h = (min / 60.0).roundToInt()
            return "in $h hour${if (h == 1) "" else "s"}"
        }
        val d = (min / 1440.0).roundToInt()
        return "in $d day${if (d == 1) "" else "s"}"
    }

    fun fmtDue(due: String, nowMs: Long = System.currentTimeMillis()): String {
        val ms = toMillis(due) ?: return "No valid due date"
        val dueDay = Calendar.getInstance().apply {
            timeInMillis = ms
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val nowDay = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val diff = ((dueDay - nowDay).toDouble() / PupConstants.DAY_MS).roundToInt()
        val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        val time = timeFmt.format(Date(ms))
        return when (diff) {
            0 -> "Today $time"
            1 -> "Tomorrow $time"
            -1 -> "Yesterday $time"
            else -> SimpleDateFormat("EEE, MMM d, h:mm a", Locale.getDefault()).format(Date(ms))
        }
    }

    fun fmtWhen(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        val mins = ((nowMs - ms).toDouble() / 60_000.0).roundToInt()
        if (mins < 1) return "just now"
        if (mins < 60) return "$mins min ago"
        val h = (mins / 60.0).roundToInt()
        if (h < 24) return "$h h ago"
        return SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(ms))
    }

    fun fmtTime(hhmm: String): String {
        val mins = parseHHMM(hhmm) ?: return hhmm
        val cal = Calendar.getInstance().apply {
            set(2000, Calendar.JANUARY, 1, mins / 60, mins % 60, 0)
        }
        return SimpleDateFormat("h:mm a", Locale.getDefault()).format(cal.time)
    }

    fun fmtDateShort(dateKey: String): String {
        val c = parseDateKey(dateKey) ?: return dateKey
        val cal = Calendar.getInstance().apply {
            clear()
            set(c.y, c.m - 1, c.d)
        }
        return SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(cal.time)
    }

    fun fmtDateLong(ms: Long): String =
        SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(ms))

    fun daysLabel(days: List<Int>): String {
        val sorted = days.distinct().sorted()
        return when (sorted) {
            listOf(0, 1, 2, 3, 4, 5, 6) -> "Every day"
            listOf(1, 2, 3, 4, 5) -> "Weekdays"
            listOf(0, 6) -> "Weekends"
            else -> sorted.filter { it in 0..6 }.joinToString(", ") { DAY_NAMES[it] }
        }
    }
}
