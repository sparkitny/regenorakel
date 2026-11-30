package de.regenorakel

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class RadarWidgetUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val updated = renderAndPushToAllWidgets(applicationContext, progressive = false)
        // If network was blocked (e.g. Android Doze while locked), retry automatically on wake/unlock
        return if (updated) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "regenorakel_widget_periodic_update"
        private const val IMMEDIATE_WORK_NAME = "regenorakel_widget_immediate_update"

        suspend fun renderAndPushToAllWidgets(
            context: Context,
            progressive: Boolean = true
        ): Boolean {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val component = ComponentName(appCtx, RadarWidgetProvider::class.java)
            val widgetIds = manager.getAppWidgetIds(component)
            if (widgetIds.isEmpty()) return true

            val prefs = AppPreferences(appCtx)
            val location = LocationHelper.getBestLastKnownLocation(appCtx)
                ?.also { prefs.saveLastLocation(it) }
                ?: prefs.getLastLocation()

            val autoPlay = prefs.widgetAutoPlay

            val frames = RadarWidgetRenderer.renderForecastFrames(
                context = appCtx,
                location = location,
                providerMode = prefs.radarProviderMode,
                zoom = prefs.widgetZoom,
                includeForecastFrames = autoPlay,
                onFirstFrameReady = if (progressive && autoPlay) {
                    { firstFrame ->
                        val previewViews = RadarWidgetProvider.buildRemoteViews(
                            context = appCtx,
                            frames = listOf(firstFrame),
                            isAutoPlaying = false,
                            showPauseIcon = true
                        )
                        for (widgetId in widgetIds) {
                            manager.updateAppWidget(widgetId, previewViews)
                        }
                    }
                } else {
                    null
                }
            )

            // Do not overwrite an existing valid widget with empty/failed frames
            if (frames.isEmpty()) return false

            val finalViews = RadarWidgetProvider.buildRemoteViews(
                context = appCtx,
                frames = frames,
                isAutoPlaying = autoPlay
            )

            for (widgetId in widgetIds) {
                manager.updateAppWidget(widgetId, finalViews)
            }
            return true
        }

        fun enqueueImmediate(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val widgetIds = manager.getAppWidgetIds(
                ComponentName(context, RadarWidgetProvider::class.java)
            )
            if (widgetIds.isEmpty()) return

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<RadarWidgetUpdateWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(
                    IMMEDIATE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
        }

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<RadarWidgetUpdateWorker>(
                15,
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(PERIODIC_WORK_NAME)
        }
    }
}
