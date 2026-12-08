package com.puptracker.app.data

import android.content.Context
import com.puptracker.app.BuildConfig
import com.puptracker.app.sync.LanSync
import com.puptracker.app.system.LiveAlerts
import com.puptracker.app.system.LiveService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Owns the single [LanSync] instance for the whole process so it can keep listening
 * while screens are closed. Routes incoming partner syncs to [PupRepository] when active
 * or to [LiveAlerts] when in the background.
 */
class SyncHub private constructor(context: Context) : LanSync.Listener {
    private val app: Context = context.applicationContext

    override fun onSyncEvent(type: String, data: JSONObject) {
        if (type == "syncResult" && data.optBoolean("ok")) {
            LiveAlerts.markSeen(app, data.optString("payload", ""))
        }
        if (type == "remotePairVerify" && !PupRepository.isUiForeground()) {
            LiveAlerts.pairingCheck(app)
        }
        if (type == "pairResult") {
            LiveService.refreshIfRunning()
        }
        PupRepository.get(app).handleLanSyncEvent(type, data)
    }

    @Throws(Exception::class)
    override fun mergeFromPartner(peer: String, payloadJson: String): String {
        if (PupRepository.isUiForeground()) {
            LiveAlerts.markSeen(app, payloadJson)
            return PupRepository.get(app).mergeFromPartnerInForeground(peer, payloadJson)
        }
        val reply = LiveAlerts.receiveInBackground(app, peer, payloadJson)
        val ids = pendingProofIds(payloadJson)
        if (ids.isNotEmpty() && LiveAlerts.isOn(app)) {
            lanSync(app).fetchMedia(peer, ids)
        }
        return reply
    }

    companion object {
        @Volatile
        private var instance: LanSync? = null

        @JvmStatic
        fun lanSync(c: Context): LanSync {
            val current = instance
            if (current != null) return current
            return synchronized(this) {
                instance ?: LanSync(c.applicationContext, SyncHub(c), BuildConfig.DEBUG).also {
                    instance = it
                }
            }
        }

        fun pendingProofIds(payloadJson: String): List<String> {
            val ids = mutableListOf<String>()
            try {
                val data = JSONObject(payloadJson).optJSONObject("data") ?: return ids
                val subs: JSONArray = data.optJSONArray("submissions") ?: return ids
                var i = 0
                while (i < subs.length() && i < 200) {
                    val s = subs.optJSONObject(i)
                    i++
                    if (s == null || s.optString("status") != "pending") continue
                    val photos = s.optJSONArray("photos")
                    if (photos != null) {
                        var j = 0
                        while (j < photos.length() && j < 10) {
                            val pid = photos.optString(j, "")
                            if (pid.isNotEmpty()) ids.add(pid)
                            j++
                        }
                    }
                    val audio = s.optString("audio", "")
                    if (audio.isNotEmpty()) ids.add(audio)
                }
            } catch (_: Exception) {
            }
            return ids
        }
    }
}
