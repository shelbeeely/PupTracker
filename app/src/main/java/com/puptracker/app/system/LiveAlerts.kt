package com.puptracker.app.system

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.util.Log
import com.puptracker.app.MainActivity
import com.puptracker.app.R
import com.puptracker.app.sync.RemotePair
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.regex.Pattern

object LiveAlerts {
    private const val TAG = "PupLive"
    const val PREFS = "pup_live"
    private const val SEEN = "pup_live_seen"
    const val CH_PARTNER = "partner"
    const val CH_CLICKS = "clicks"
    const val CH_QUIET = "partner_quiet"
    const val CH_LIVE = "live"
    private const val INBOX = "live-inbox.json"
    private const val SNAPSHOT = "live-snapshot.json"
    private val PEER = Pattern.compile("^[A-Za-z0-9_-]{1,64}$")
    private val ALERT_ID = Pattern.compile("^[A-Za-z0-9:_-]{1,160}$")
    private val HHMM = Pattern.compile("^([01]\\d|2[0-3]):([0-5]\\d)$")
    private const val SEEN_TTL_MS = 3L * 24 * 3600 * 1000
    private const val CLICK_NOTIFICATION = 7201
    private val FILES = Any()

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isOn(c: Context): Boolean = prefs(c).getBoolean("on", false)

    fun checksOn(c: Context): Boolean = prefs(c).getBoolean("check", false)

    fun takesInBackground(c: Context): Boolean = isOn(c) || checksOn(c)

    fun configure(
        c: Context,
        on: Boolean,
        check: Boolean,
        privacy: String,
        sound: String,
        quietEnabled: Boolean,
        quietStart: String,
        quietEnd: String,
        partnerName: String
    ) {
        prefs(c).edit()
            .putBoolean("on", on)
            .putBoolean("check", check)
            .putBoolean("detailed", privacy == "detailed")
            .putBoolean("soundOff", sound == "off")
            .putBoolean("quietEnabled", quietEnabled)
            .putString("quietStart", if (HHMM.matcher(quietStart).matches()) quietStart else "22:00")
            .putString("quietEnd", if (HHMM.matcher(quietEnd).matches()) quietEnd else "07:00")
            .putString("partnerName", ReminderScheduler.trim(partnerName, 32))
            .apply()
        if (!on && !check) dropSnapshots(c, null)
    }

    private fun snapshotName(peer: String) = "live-snapshot-$peer.json"
    private fun inboxName(peer: String) = "live-inbox-$peer.json"

    fun setSnapshot(c: Context, peer: String?, json: String) {
        if (!takesInBackground(c) || peer == null || !PEER.matcher(peer).matches()) return
        synchronized(FILES) { writeFile(c, snapshotName(peer), json) }
    }

    fun dropSnapshots(c: Context, keep: Collection<String>?) {
        synchronized(FILES) {
            File(c.filesDir, SNAPSHOT).delete()
            val fs = c.filesDir.listFiles() ?: return
            for (f in fs) {
                val n = f.name
                if (!n.startsWith("live-snapshot-") || !n.endsWith(".json")) continue
                val peer = n.substring("live-snapshot-".length, n.length - ".json".length)
                if (keep == null || peer !in keep) f.delete()
            }
        }
    }

    data class InboxItem(val peer: String, val payload: String)

    fun takeInbox(c: Context, onlyPeer: String?): List<InboxItem> {
        val out = mutableListOf<InboxItem>()
        synchronized(FILES) {
            val legacy = File(c.filesDir, INBOX)
            val old = readFile(legacy)
            if (old != null && !onlyPeer.isNullOrEmpty()) out.add(InboxItem(onlyPeer, old))
            legacy.delete()
            val fs = c.filesDir.listFiles()
            if (fs != null) {
                for (f in fs) {
                    val n = f.name
                    if (!n.startsWith("live-inbox-") || !n.endsWith(".json")) continue
                    val peer = n.substring("live-inbox-".length, n.length - ".json".length)
                    val s = readFile(f)
                    f.delete()
                    if (s != null && PEER.matcher(peer).matches()) out.add(InboxItem(peer, s))
                }
            }
        }
        return out
    }

    @Throws(IOException::class)
    fun receiveInBackground(c: Context, peer: String?, payloadJson: String): String {
        if (!takesInBackground(c)) throw IOException("not listening")
        if (peer == null || !PEER.matcher(peer).matches()) throw IOException("bad partner")
        val snapshot = synchronized(FILES) { readFile(File(c.filesDir, snapshotName(peer))) }
            ?: throw IOException("no snapshot yet")
        val p = try {
            JSONObject(payloadJson)
        } catch (_: JSONException) {
            throw IOException("bad payload")
        }
        if (!p.optString("format").startsWith("pup-tracker-sync-")) throw IOException("bad payload")
        if (peer != p.optString("from")) throw IOException("payload from someone else")
        synchronized(FILES) { writeFile(c, inboxName(peer), payloadJson) }
        handleAlerts(c, p.optJSONArray("alerts"), true, senderName(p, peer))
        return snapshot
    }

    private fun senderName(payload: JSONObject, peer: String): String {
        val data = payload.optJSONObject("data")
        val members = data?.optJSONObject("members")
        val m = members?.optJSONObject(peer)
        return if (m == null) "" else ReminderScheduler.trim(m.optString("name", ""), 32)
    }

    fun markSeen(c: Context, payloadJson: String?) {
        if (payloadJson.isNullOrEmpty()) return
        try {
            handleAlerts(c, JSONObject(payloadJson).optJSONArray("alerts"), false, "")
        } catch (_: JSONException) {
        }
    }

    private fun handleAlerts(c: Context, alerts: JSONArray?, show: Boolean, sender: String) {
        if (alerts == null) return
        val seen = c.getSharedPreferences(SEEN, Context.MODE_PRIVATE)
        val ed = seen.edit()
        val now = System.currentTimeMillis()
        for ((k, v) in seen.all) {
            if (v !is Long || now - v > SEEN_TTL_MS) ed.remove(k)
        }
        var i = 0
        while (i < alerts.length() && i < 40) {
            val a = alerts.optJSONObject(i)
            i++
            if (a == null) continue
            val id = a.optString("id", "")
            if (!ALERT_ID.matcher(id).matches() || seen.contains(id)) continue
            ed.putLong(id, now)
            if (show) {
                post(
                    c,
                    id,
                    a.optString("kind", ""),
                    ReminderScheduler.trim(a.optString("title", ""), 80),
                    ReminderScheduler.trim(a.optString("text", ""), 160),
                    sender
                )
            }
        }
        ed.apply()
    }

    fun ensureChannels(c: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH_PARTNER) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CH_PARTNER,
                    c.getString(R.string.channel_partner),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = c.getString(R.string.channel_partner_description)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
        if (nm.getNotificationChannel(CH_CLICKS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CH_CLICKS,
                    c.getString(R.string.channel_clicks),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = c.getString(R.string.channel_clicks_description)
                    setSound(
                        clickerUri(c),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 45, 90, 45)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
        if (nm.getNotificationChannel(CH_QUIET) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CH_QUIET,
                    c.getString(R.string.channel_quiet),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = c.getString(R.string.channel_quiet_description)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
        if (nm.getNotificationChannel(CH_LIVE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CH_LIVE,
                    c.getString(R.string.channel_live),
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    description = c.getString(R.string.channel_live_description)
                    setShowBadge(false)
                }
            )
        }
    }

    fun clickerUri(c: Context): Uri =
        Uri.parse("android.resource://${c.packageName}/${R.raw.clicker}")

    fun canNotify(c: Context): Boolean {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < 33 ||
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    fun pairingCheck(c: Context) {
        if (!ReminderReceiver.canNotify(c)) return
        ensureChannels(c)
        val b = builder(c, CH_PARTNER)
            .setSmallIcon(R.drawable.ic_stat_paw)
            .setColor(0xFFE6A4EF.toInt())
            .setContentTitle(c.getString(R.string.pair_check_title))
            .setContentText(c.getString(R.string.pair_check_text))
            .setAutoCancel(true)
            .setContentIntent(openApp(c, 3))
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(RemotePair.CONFIRM_TIMEOUT_MS.toLong())
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        try {
            nm?.notify(7200, b.build())
        } catch (_: SecurityException) {
        }
    }

    fun openApp(c: Context, requestCode: Int): PendingIntent {
        val open = Intent(c, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            c, requestCode, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @Suppress("DEPRECATION")
    fun builder(c: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, channel) else Notification.Builder(c)

    @Suppress("DEPRECATION")
    private fun post(c: Context, id: String, kind: String, title: String, text: String, sender: String) {
        if (!canNotify(c)) return
        ensureChannels(c)
        val p = prefs(c)
        val click = kind == "click"
        val urgent = kind == "checkin"
        val quiet = !urgent && inQuietHours(p)
        val channel = when {
            quiet -> CH_QUIET
            click -> CH_CLICKS
            else -> CH_PARTNER
        }
        val app = c.getString(R.string.app_name)
        val partner = if (sender.isNotEmpty()) sender else p.getString("partnerName", "") ?: ""
        val genericText = if (click) {
            c.getString(R.string.live_generic_click)
        } else {
            c.getString(R.string.live_generic, partner.ifEmpty { c.getString(R.string.your_partner) })
        }
        val detailed = p.getBoolean("detailed", false)
        val shownTitle = if (detailed && title.isNotEmpty()) title else app
        val shownText = if (detailed) {
            text.ifEmpty { if (click) c.getString(R.string.live_generic_click) else "" }
        } else {
            genericText
        }

        val publicVersion = builder(c, channel)
            .setSmallIcon(R.drawable.ic_stat_paw)
            .setContentTitle(app)
            .setContentText(genericText)
            .build()

        val nb = builder(c, channel)
            .setSmallIcon(R.drawable.ic_stat_paw)
            .setColor(0xFFE6A4EF.toInt())
            .setContentTitle(shownTitle)
            .setContentText(shownText)
            .setStyle(Notification.BigTextStyle().bigText(shownText))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setContentIntent(openApp(c, 1))

        if (Build.VERSION.SDK_INT < 26) {
            nb.setPriority(if (quiet) Notification.PRIORITY_LOW else Notification.PRIORITY_HIGH)
            if (!quiet) {
                if (click && !p.getBoolean("soundOff", false)) nb.setSound(clickerUri(c))
                else if (!click) nb.setDefaults(Notification.DEFAULT_SOUND)
                nb.setVibrate(longArrayOf(0, 45, 90, 45))
            }
        }
        val nid = if (click) CLICK_NOTIFICATION else 7300 + (id.hashCode() and 0x3ff)
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            nm.notify(nid, nb.build())
            val posted = HashSet(p.getStringSet("posted", emptySet()) ?: emptySet())
            posted.add(nid.toString())
            p.edit().putStringSet("posted", posted).apply()
        } catch (_: SecurityException) {
            Log.w(TAG, "notify blocked")
        }
    }

    fun clearPosted(c: Context) {
        val p = prefs(c)
        val posted = p.getStringSet("posted", null)
        if (posted.isNullOrEmpty()) return
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        for (s in posted) {
            try {
                nm?.cancel(s.toInt())
            } catch (_: NumberFormatException) {
            }
        }
        p.edit().remove("posted").apply()
    }

    private fun inQuietHours(p: SharedPreferences): Boolean {
        if (!p.getBoolean("quietEnabled", false)) return false
        val start = minutes(p.getString("quietStart", "22:00") ?: "22:00")
        val end = minutes(p.getString("quietEnd", "07:00") ?: "07:00")
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return when {
            start == end -> false
            start < end -> now in start until end
            else -> now >= start || now < end
        }
    }

    private fun minutes(hhmm: String): Int = try {
        hhmm.substring(0, 2).toInt() * 60 + hhmm.substring(3, 5).toInt()
    } catch (_: Exception) {
        0
    }

    private fun writeFile(c: Context, name: String, content: String) {
        val dir = c.filesDir
        val tmp = File(dir, "$name.tmp")
        try {
            FileOutputStream(tmp).use { it.write(content.toByteArray(StandardCharsets.UTF_8)) }
        } catch (_: IOException) {
            tmp.delete()
            return
        }
        if (!tmp.renameTo(File(dir, name))) tmp.delete()
    }

    private fun readFile(f: File): String? {
        if (!f.exists()) return null
        return try {
            FileInputStream(f).use { input ->
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(16384)
                var n: Int
                while (input.read(chunk).also { n = it } > 0) buf.write(chunk, 0, n)
                buf.toString("UTF-8")
            }
        } catch (_: IOException) {
            null
        }
    }
}
