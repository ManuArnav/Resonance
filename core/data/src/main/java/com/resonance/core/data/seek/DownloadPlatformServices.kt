package com.resonance.core.data.seek

import android.app.Notification
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

object DownloadPlatformScheduler {
    private const val JOB_ID = 4401
    const val NOTIFICATION_ID = 4402
    const val CHANNEL_ID = "resonance_downloads"

    fun scheduleOrStart(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val component = ComponentName(context, DownloadTransferJobService::class.java)
            val jobInfo = JobInfo.Builder(JOB_ID, component)
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            scheduler.schedule(jobInfo)
        } else {
            val intent = Intent(context, DownloadForegroundService::class.java)
            context.startForegroundService(intent)
        }
    }

    fun buildNotification(context: Context, title: String, progressPercent: Int): Notification {
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading: $title")
            .setContentText("$progressPercent%")
            .setProgress(100, progressPercent.coerceIn(0, 100), progressPercent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@AndroidEntryPoint
class DownloadTransferJobService : JobService() {

    @Inject
    lateinit var coordinator: DownloadTransferCoordinator

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        setNotification(
            params,
            DownloadPlatformScheduler.NOTIFICATION_ID,
            DownloadPlatformScheduler.buildNotification(this, "Preparing transfer...", 0),
            JOB_END_NOTIFICATION_POLICY_DETACH,
        )
        activeJob = scope.launch {
            try {
                coordinator.processPendingDownloads { title, pct ->
                    setNotification(
                        params,
                        DownloadPlatformScheduler.NOTIFICATION_ID,
                        DownloadPlatformScheduler.buildNotification(this@DownloadTransferJobService, title, pct),
                        JOB_END_NOTIFICATION_POLICY_DETACH,
                    )
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeJob?.cancel()
        return true
    }
}

@AndroidEntryPoint
class DownloadForegroundService : Service() {

    @Inject
    lateinit var coordinator: DownloadTransferCoordinator

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initialNotification = DownloadPlatformScheduler.buildNotification(this, "Preparing transfer...", 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                DownloadPlatformScheduler.NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(DownloadPlatformScheduler.NOTIFICATION_ID, initialNotification)
        }

        if (activeJob?.isActive != true) {
            activeJob = scope.launch {
                try {
                    coordinator.processPendingDownloads { title, pct ->
                        val manager = getSystemService(android.app.NotificationManager::class.java)
                        manager.notify(
                            DownloadPlatformScheduler.NOTIFICATION_ID,
                            DownloadPlatformScheduler.buildNotification(this@DownloadForegroundService, title, pct),
                        )
                    }
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeJob?.cancel()
        super.onDestroy()
    }
}
