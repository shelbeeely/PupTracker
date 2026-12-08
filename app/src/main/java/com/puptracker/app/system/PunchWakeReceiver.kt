package com.puptracker.app.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.puptracker.app.data.SyncHub
import com.puptracker.app.sync.LanSync

/**
 * Holds a short partial wake lock during scheduled background hole-punch sync windows.
 */
class PunchWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || intent.action != LanSync.ACTION_PUNCH_WAKE) return
        val hold = SyncHub.lanSync(context).wakeHoldFor(intent.getLongExtra("slot", 0L))
        if (hold <= 0L) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PupTracker:sync").apply {
            setReferenceCounted(false)
        }
        wl.acquire(hold)
    }
}
