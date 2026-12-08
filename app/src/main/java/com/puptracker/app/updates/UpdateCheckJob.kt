package com.puptracker.app.updates

import android.app.job.JobParameters
import android.app.job.JobService

/**
 * Periodic background GitHub update check job respecting user-configured interval & network availability.
 */
class UpdateCheckJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        UpdateManager.get(applicationContext).checkForUpdates {
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
