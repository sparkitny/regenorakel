package de.regenorakel

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class RainAlertWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = AppPreferences(applicationContext)
        if (!prefs.rainAlertsEnabled) return Result.success()

        val location = LocationHelper.getBestLastKnownLocation(applicationContext)
            ?.also { prefs.saveLastLocation(it) }
            ?: prefs.getLastLocation()
            ?: return Result.success()

        val checkResult = RainForecastChecker.checkForApproachingRain(
            location = location,
            providerMode = prefs.radarProviderMode
        )

        if (checkResult.successfulChecks == 0) return Result.retry()

        val approachingMin = checkResult.approachingInMinutes
        val approachingTime = checkResult.approachingLocalTime

        val shouldNotifyNow = checkResult.isRainingNow
        val shouldNotifyApproaching = !checkResult.isRainingNow &&
            approachingMin != null &&
            approachingTime != null

        if (shouldNotifyNow || shouldNotifyApproaching) {
            val nowMs = System.currentTimeMillis()
            val lastNotifiedMs = prefs.lastNotificationTimestampMs
            if (nowMs - lastNotifiedMs >= NOTIFICATION_COOLDOWN_MS) {
                RainNotificationHelper.showApproachingRainNotification(
                    context = applicationContext,
                    minutesUntilRain = if (shouldNotifyNow) 0 else approachingMin!!,
                    localTimeLabel = if (shouldNotifyNow) "Jetzt" else approachingTime!!
                )
                prefs.lastNotificationTimestampMs = nowMs
            }
        }

        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "regenorakel_rain_alert_periodic"
        private const val NOTIFICATION_COOLDOWN_MS = 60L * 60L * 1000L // 60 minutes

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<RainAlertWorker>(
                15,
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(WORK_NAME)
        }
    }
}
