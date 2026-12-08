package com.puptracker.app

import android.app.Application
import com.puptracker.app.data.PupRepository
import com.puptracker.app.system.LiveAlerts
import com.puptracker.app.system.LiveService
import com.puptracker.app.system.ReminderReceiver
import com.puptracker.app.updates.UpdateManager

class PupTrackerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ReminderReceiver.ensureChannel(this)
        LiveAlerts.ensureChannels(this)
        PupRepository.get(this)
        LiveService.sync(this)
        UpdateManager.syncSchedule(this)
    }
}
