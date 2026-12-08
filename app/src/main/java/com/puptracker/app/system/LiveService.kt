package com.puptracker.app.system

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.puptracker.app.R
import com.puptracker.app.data.SyncHub

/**
 * Live notifications: keeps this phone listening for the paired partner while the
 * app is closed. Runs only while Live notifications are enabled and paired, or while
 * a pairing invite/join session is actively open.
 */
class LiveService : Service() {
    companion object {
        private const val TAG = "PupLive"
        const val NOTIFICATION_ID = 7100
        private const val PAIRING_CHECK_MS = 15_000L

        private const val NONE = 0
        private const val LIVE = 1
        private const val PAIRING = 2

        @Volatile
        private var running: LiveService? = null

        private fun liveWanted(c: Context): Boolean =
            LiveAlerts.isOn(c) && SyncHub.lanSync(c).isPaired()

        private fun wanted(c: Context): Int {
            if (liveWanted(c)) return LIVE
            return if (SyncHub.lanSync(c).farPairingActive()) PAIRING else NONE
        }

        fun sync(c: Context) {
            MailCheckJob.sync(c)
            val i = Intent(c, LiveService::class.java)
            val want = wanted(c) != NONE
            try {
                when {
                    !want -> c.stopService(i)
                    running != null -> running?.refreshSoon()
                    Build.VERSION.SDK_INT >= 26 -> c.startForegroundService(i)
                    else -> c.startService(i)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "live service not started: ${e.javaClass.simpleName}")
            }
        }

        fun refreshIfRunning() {
            running?.refreshSoon()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable { refresh() }
    private var mode = NONE
    private var listening = false
    private var wakeLock: PowerManager.WakeLock? = null

    private fun refreshSoon() {
        handler.post(check)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val want = wanted(this)
        try {
            LiveAlerts.ensureChannels(this)
            val n = notification(if (want == NONE) LIVE else want)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "can't run in the foreground: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        running = this
        mode = if (want == NONE) LIVE else want
        refresh()
        return if (mode == LIVE) START_STICKY else START_NOT_STICKY
    }

    private fun refresh() {
        handler.removeCallbacks(check)
        if (running !== this) return
        val want = wanted(this)
        if (want == NONE) {
            letSleep()
            stopSelf()
            return
        }
        if (want != mode) {
            mode = want
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            try {
                nm?.notify(NOTIFICATION_ID, notification(want))
            } catch (_: RuntimeException) {
            }
        }
        if (want == LIVE && !listening) {
            listening = true
            SyncHub.lanSync(this).setBackgroundListening(true)
        }
        if (want == PAIRING) {
            stayAwake()
            handler.postDelayed(check, PAIRING_CHECK_MS)
        } else {
            letSleep()
        }
    }

    private fun stayAwake() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PupTracker:pairing").apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(PAIRING_CHECK_MS + 45_000L)
        } catch (e: RuntimeException) {
            Log.w(TAG, "can't keep awake: ${e.javaClass.simpleName}")
        }
    }

    private fun letSleep() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: RuntimeException) {
        }
    }

    private fun notification(want: Int): Notification {
        val partner = LiveAlerts.prefs(this).getString("partnerName", "") ?: ""
        val pairing = want == PAIRING
        val text = if (pairing) {
            getString(R.string.pair_wait_text)
        } else {
            getString(R.string.live_on_text, partner.ifEmpty { getString(R.string.your_partner) })
        }
        return LiveAlerts.builder(this, LiveAlerts.CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_paw)
            .setColor(0xFFE6A4EF.toInt())
            .setContentTitle(getString(if (pairing) R.string.pair_wait_title else R.string.live_on_title))
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(LiveAlerts.openApp(this, 2))
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        letSleep()
        if (running === this) running = null
        if (listening) SyncHub.lanSync(this).setBackgroundListening(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
