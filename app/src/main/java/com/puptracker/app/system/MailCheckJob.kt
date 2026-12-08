package com.puptracker.app.system

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.puptracker.app.BuildConfig
import com.puptracker.app.data.SyncHub

/**
 * Periodic relay mailbox check job when Live notifications are disabled.
 */
class MailCheckJob : JobService() {
    companion object {
        private const val TAG = "PupCheck"
        const val JOB_ID = 7400
        const val EVERY_MS = 30 * 60_000L
        private const val FLEX_MS = 10 * 60_000L
        private const val RUN_MS = 30_000L

        fun wanted(c: Context): Boolean =
            LiveAlerts.checksOn(c) && !LiveAlerts.isOn(c) && SyncHub.lanSync(c).canCheckMail()

        fun sync(c: Context) {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            try {
                if (!wanted(c)) {
                    if (scheduled(js)) js.cancel(JOB_ID)
                    return
                }
                if (scheduled(js)) return
                val b = JobInfo.Builder(JOB_ID, ComponentName(c, MailCheckJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                if (Build.VERSION.SDK_INT >= 24) {
                    b.setPeriodic(EVERY_MS, FLEX_MS)
                } else {
                    b.setPeriodic(EVERY_MS)
                }
                js.schedule(b.build())
            } catch (e: RuntimeException) {
                Log.w(TAG, "background checks not scheduled: ${e.javaClass.simpleName}")
            }
        }

        private fun scheduled(js: JobScheduler): Boolean =
            js.allPendingJobs.any { it.id == JOB_ID }
    }

    @Volatile
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!wanted(this)) {
            sync(this)
            return false
        }
        LiveAlerts.ensureChannels(this)
        val t = Thread({
            var reached = 0
            try {
                reached = SyncHub.lanSync(this).checkMail(RUN_MS)
            } catch (e: RuntimeException) {
                Log.w(TAG, "check failed: ${e.javaClass.simpleName}")
            }
            if (BuildConfig.DEBUG) Log.d(TAG, "checked the relay: $reached line(s) reached")
            worker = null
            jobFinished(params, false)
        }, "pup-mail-check")
        t.isDaemon = true
        worker = t
        t.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        return false
    }
}
