package com.puptracker.app.system

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.puptracker.app.sync.LanSync
import com.puptracker.app.sync.ProofFiles
import java.io.File
import java.security.SecureRandom

class ProofAudioRecorder(private val context: Context) {
    companion object {
        const val MAX_RECORDING_MS = 3 * 60 * 1000
    }

    data class RecordingResult(val ok: Boolean, val id: String? = null, val durationMs: Long = 0L, val error: String? = null)

    private var recorder: MediaRecorder? = null
    private var recordingId: String? = null
    private var startedAt: Long = 0L
    private val random = SecureRandom()

    val isRecording: Boolean
        get() = recorder != null

    fun elapsedMs(): Long = if (recorder != null) SystemClock.elapsedRealtime() - startedAt else 0L

    @Suppress("DEPRECATION")
    fun start(onMaxDurationReached: () -> Unit): String? {
        if (recorder != null) return null
        val id = ProofFiles.newId("au", random)
        val out = LanSync.proofFiles(context).scratch(id)
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(64000)
            r.setMaxDuration(MAX_RECORDING_MS)
            r.setOutputFile(out.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    onMaxDurationReached()
                }
            }
            r.prepare()
            r.start()
            recorder = r
            recordingId = id
            startedAt = SystemClock.elapsedRealtime()
            null
        } catch (_: Exception) {
            try {
                r.release()
            } catch (_: Exception) {
            }
            out.delete()
            "Recording couldn't start. Is another app using the microphone?"
        }
    }

    fun stop(keep: Boolean): RecordingResult? {
        val r = recorder ?: return null
        val id = recordingId
        val ms = SystemClock.elapsedRealtime() - startedAt
        recorder = null
        recordingId = null
        var ok = true
        try {
            r.stop()
        } catch (_: RuntimeException) {
            ok = false
        }
        try {
            r.release()
        } catch (_: Exception) {
        }
        val files = LanSync.proofFiles(context)
        return if (keep && ok && id != null && files.adopt(id)) {
            RecordingResult(ok = true, id = id, durationMs = ms)
        } else {
            if (id != null) files.delete(id)
            RecordingResult(
                ok = false,
                error = if (keep) "That recording was too short. Try again." else null
            )
        }
    }
}

class ProofAudioPlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private var currentId: String? = null

    fun playingId(): String? = if (player?.isPlaying == true) currentId else null

    fun play(id: String, onFinished: () -> Unit): Boolean {
        if (!ProofFiles.validId(id)) return false
        val files = LanSync.proofFiles(context)
        val f: File = files.file(id) ?: return false
        if (!f.exists()) return false
        stop()
        return try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(f.absolutePath)
                setOnCompletionListener {
                    stop()
                    onFinished()
                }
                prepare()
                start()
            }
            player = mp
            currentId = id
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        val p = player
        player = null
        currentId = null
        if (p != null) {
            try {
                if (p.isPlaying) p.stop()
            } catch (_: Exception) {
            }
            try {
                p.release()
            } catch (_: Exception) {
            }
        }
    }
}
