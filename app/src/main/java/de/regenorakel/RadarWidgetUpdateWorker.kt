package de.regenorakel

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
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
        renderAndPushToAllWidgets(applicationContext)
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "regenorakel_widget_periodic_update"
        private const val IMMEDIATE_WORK_NAME = "regenorakel_widget_immediate_update"

        suspend fun renderAndPushToAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val component = ComponentName(appCtx, RadarWidgetProvider::class.java)
            val widgetIds = manager.getAppWidgetIds(component)
            if (widgetIds.isEmpty()) return

            val prefs = AppPreferences(appCtx)
            val location = LocationHelper.getBestLastKnownLocation(appCtx)
                ?.also { prefs.saveLastLocation(it) }
                ?: prefs.getLastLocation()

            val frames = RadarWidgetRenderer.renderForecastFrames(
                context = appCtx,
                location = location,
                basemapType = prefs.basemapType,
                zoom = prefs.widgetZoom
            )

            val views = RadarWidgetProvider.buildRemoteViews(
                context = appCtx,
                frames = frames,
                isAutoPlaying = prefs.widgetAutoPlay
            )

            for (widgetId in widgetIds) {
                manager.updateAppWidget(widgetId, views)
            }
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
