package com.puptracker.app.system

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.puptracker.app.R
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

object SoundAndHaptics {
    private var pool: SoundPool? = null
    private var clickSoundId: Int = 0
    private var poolLoaded: Boolean = false
    private var waitingVolume: Float = -1f

    @Synchronized
    fun playSound(context: Context, kind: String, volume: Float = 0.5f) {
        if (kind == "off") return
        val vol = volume.coerceIn(0f, 1f)
        if (vol <= 0f) return
        when (kind) {
            "chime" -> playTone(vol, doubleArrayOf(587.33, 880.0), 0.16, 0.08)
            "pop" -> playTone(vol, doubleArrayOf(420.0, 680.0), 0.07, 0.0)
            else -> playClickerPool(context.applicationContext, vol)
        }
    }

    @Synchronized
    private fun playClickerPool(appContext: Context, vol: Float) {
        try {
            if (pool == null) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val sp = SoundPool.Builder()
                    .setMaxStreams(4)
                    .setAudioAttributes(attrs)
                    .build()
                sp.setOnLoadCompleteListener { p, sampleId, status ->
                    synchronized(this) {
                        poolLoaded = (status == 0)
                        if (poolLoaded && waitingVolume >= 0f) {
                            p.play(sampleId, waitingVolume, waitingVolume, 1, 0, 1f)
                        }
                        waitingVolume = -1f
                    }
                }
                clickSoundId = sp.load(appContext, R.raw.clicker, 1)
                pool = sp
            }
            val sp = pool ?: return
            if (poolLoaded) {
                sp.play(clickSoundId, vol, vol, 1, 0, 1f)
            } else {
                waitingVolume = vol
            }
        } catch (_: RuntimeException) {
        }
    }

    fun playClickBurst(context: Context, count: Int, soundKind: String, volume: Float) {
        if (soundKind == "off" || count <= 0) return
        val hits = count.coerceAtMost(10)
        if (hits == 1) {
            playSound(context, soundKind, volume)
            return
        }
        thread(isDaemon = true, name = "pup-click-burst") {
            for (i in 0 until hits) {
                playSound(context, soundKind, volume)
                if (i + 1 < hits) {
                    try {
                        Thread.sleep(380)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }
    }

    private fun playTone(vol: Float, freqs: DoubleArray, noteSec: Double, gapSec: Double) {
        thread(isDaemon = true, name = "pup-tone") {
            try {
                val rate = 22050
                val noteSamples = (rate * noteSec).toInt()
                val gapSamples = (rate * gapSec).toInt()
                val total = freqs.size * noteSamples + (freqs.size - 1).coerceAtLeast(0) * gapSamples
                val pcm = ShortArray(total)
                var pos = 0
                for ((idx, f) in freqs.withIndex()) {
                    for (i in 0 until noteSamples) {
                        val t = i.toDouble() / rate
                        val env = exp(-t * 14.0) * (1.0 - exp(-t * 160.0))
                        val sample = sin(2.0 * PI * f * t) * env * vol * 0.45
                        pcm[pos++] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                    if (idx + 1 < freqs.size) {
                        pos += gapSamples
                    }
                }
                val minBuf = AudioTrack.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(pcm.size * 2)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(((total.toDouble() / rate) * 1000).toLong() + 60L)
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    fun buzz(context: Context, pulses: Int = 1) {
        try {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (v == null || !v.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= 26) {
                if (pulses <= 1) {
                    v.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 40, 80, 40), -1))
                }
            } else {
                if (pulses <= 1) v.vibrate(35)
                else v.vibrate(longArrayOf(0, 40, 80, 40), -1)
            }
        } catch (_: RuntimeException) {
        }
    }
}
