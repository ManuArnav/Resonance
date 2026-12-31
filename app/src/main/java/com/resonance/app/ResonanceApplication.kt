package com.resonance.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ResonanceApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setJobSchedulerJobIdRange(10_000, 20_000)
            .build()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val downloadChannel = NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                "Music Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Soulseek music downloads and tag embedding progress"
            }
            manager.createNotificationChannel(downloadChannel)
        }
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "resonance_downloads"
    }
}
