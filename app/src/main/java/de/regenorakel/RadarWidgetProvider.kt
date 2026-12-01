package de.regenorakel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class RadarWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        RadarWidgetUpdateWorker.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        RadarWidgetUpdateWorker.cancelPeriodic(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = AppPreferences(context)
        val placeholderViews = buildRemoteViews(
            context = context,
            frames = RadarWidgetRenderer.lastRenderedFrames,
            isAutoPlaying = prefs.widgetAutoPlay
        )
        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(widgetId, placeholderViews)
        }

        RadarWidgetUpdateWorker.schedulePeriodic(context)
        triggerImmediateAsyncUpdate(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val prefs = AppPreferences(context)

        when (intent.action) {
            ACTION_REFRESH -> {
                triggerImmediateAsyncUpdate(context)
            }
            ACTION_ZOOM_IN -> {
                val oldZoom = prefs.widgetZoom
                val newZoom = (oldZoom + 1).coerceAtMost(AppPreferences.MAX_WIDGET_ZOOM)
                if (newZoom != oldZoom) {
                    prefs.widgetZoom = newZoom
                    pushInstantZoomPreview(context, zoomDelta = +1, isAutoPlaying = prefs.widgetAutoPlay)
                    triggerImmediateAsyncUpdate(context)
                }
            }
            ACTION_ZOOM_OUT -> {
                val oldZoom = prefs.widgetZoom
                val newZoom = (oldZoom - 1).coerceAtLeast(AppPreferences.MIN_WIDGET_ZOOM)
                if (newZoom != oldZoom) {
                    prefs.widgetZoom = newZoom
                    pushInstantZoomPreview(context, zoomDelta = -1, isAutoPlaying = prefs.widgetAutoPlay)
                    triggerImmediateAsyncUpdate(context)
                }
            }
            ACTION_TOGGLE_PLAY -> {
                val newAutoPlay = !prefs.widgetAutoPlay
                prefs.widgetAutoPlay = newAutoPlay
                val cached = RadarWidgetRenderer.lastRenderedFrames
                val hasEnoughFrames = if (newAutoPlay) cached.size >= FRAME_IMAGE_IDS.size else cached.isNotEmpty()
                if (hasEnoughFrames) {
                    val manager = AppWidgetManager.getInstance(context)
                    val widgetIds = manager.getAppWidgetIds(
                        ComponentName(context, RadarWidgetProvider::class.java)
                    )
                    val views = buildRemoteViews(
                        context = context,
                        frames = cached,
                        isAutoPlaying = newAutoPlay
                    )
                    for (widgetId in widgetIds) {
                        manager.updateAppWidget(widgetId, views)
                    }
                } else {
                    triggerImmediateAsyncUpdate(context)
                }
            }
        }
    }

    private fun pushInstantZoomPreview(context: Context, zoomDelta: Int, isAutoPlaying: Boolean) {
        val preview = RadarWidgetRenderer.createInstantZoomPreview(context, zoomDelta) ?: return
        val manager = AppWidgetManager.getInstance(context)
        val widgetIds = manager.getAppWidgetIds(
            ComponentName(context, RadarWidgetProvider::class.java)
        )
        val views = buildRemoteViews(
            context = context,
            frames = listOf(preview),
            isAutoPlaying = false,
            showPauseIcon = isAutoPlaying
        )
        for (widgetId in widgetIds) {
            manager.updateAppWidget(widgetId, views)
        }
    }

    private fun triggerImmediateAsyncUpdate(context: Context) {
        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        // Cancel any previous in-flight zoom/refresh so rapid taps stay responsive
        activeUpdateJob?.cancel()
        activeUpdateJob = widgetScope.launch {
            try {
                RadarWidgetUpdateWorker.renderAndPushToAllWidgets(appCtx, progressive = true)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "de.regenorakel.widget.ACTION_REFRESH"
        const val ACTION_ZOOM_IN = "de.regenorakel.widget.ACTION_ZOOM_IN"
        const val ACTION_ZOOM_OUT = "de.regenorakel.widget.ACTION_ZOOM_OUT"
        const val ACTION_TOGGLE_PLAY = "de.regenorakel.widget.ACTION_TOGGLE_PLAY"

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile
        private var activeUpdateJob: Job? = null

        private val FRAME_IMAGE_IDS = intArrayOf(
            R.id.widget_frame_image_0,
            R.id.widget_frame_image_1,
            R.id.widget_frame_image_2,
            R.id.widget_frame_image_3,
            R.id.widget_frame_image_4,
            R.id.widget_frame_image_5,
            R.id.widget_frame_image_6,
            R.id.widget_frame_image_7
        )

        private val FRAME_TIME_IDS = intArrayOf(
            R.id.widget_frame_time_0,
            R.id.widget_frame_time_1,
            R.id.widget_frame_time_2,
            R.id.widget_frame_time_3,
            R.id.widget_frame_time_4,
            R.id.widget_frame_time_5,
            R.id.widget_frame_time_6,
            R.id.widget_frame_time_7
        )

        fun buildRemoteViews(
            context: Context,
            frames: List<RenderedWidgetFrame>,
            isAutoPlaying: Boolean,
            showPauseIcon: Boolean = isAutoPlaying
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_radar)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                context,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            views.setImageViewResource(
                R.id.widget_play_pause_button,
                if (showPauseIcon) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
            )

            if (frames.isEmpty()) {
                views.setViewVisibility(R.id.widget_loading_label, View.VISIBLE)
                views.setViewVisibility(R.id.widget_flipper, View.GONE)
                views.setViewVisibility(R.id.widget_static_container, View.GONE)
                views.setOnClickPendingIntent(R.id.widget_root, openAppPendingIntent)
            } else {
                views.setViewVisibility(R.id.widget_loading_label, View.GONE)

                if (isAutoPlaying && frames.size >= FRAME_IMAGE_IDS.size) {
                    views.setViewVisibility(R.id.widget_flipper, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_static_container, View.GONE)
                    for (i in FRAME_IMAGE_IDS.indices) {
                        val frame = frames[i]
                        views.setImageViewBitmap(FRAME_IMAGE_IDS[i], frame.bitmap)
                        views.setTextViewText(
                            FRAME_TIME_IDS[i],
                            "${frame.timeLabel} • ${frame.offsetLabel}"
                        )
                        views.setOnClickPendingIntent(FRAME_IMAGE_IDS[i], openAppPendingIntent)
                    }
                } else {
                    val current = frames.first()
                    views.setViewVisibility(R.id.widget_flipper, View.GONE)
                    views.setViewVisibility(R.id.widget_static_container, View.VISIBLE)
                    views.setImageViewBitmap(R.id.widget_static_image, current.bitmap)
                    views.setTextViewText(
                        R.id.widget_static_time,
                        "${current.timeLabel} • ${current.offsetLabel}"
                    )
                    views.setOnClickPendingIntent(R.id.widget_static_image, openAppPendingIntent)
                }
            }

            views.setOnClickPendingIntent(
                R.id.widget_refresh_button,
                broadcastPendingIntent(context, ACTION_REFRESH, 1)
            )
            views.setOnClickPendingIntent(
                R.id.widget_zoom_in_button,
                broadcastPendingIntent(context, ACTION_ZOOM_IN, 2)
            )
            views.setOnClickPendingIntent(
                R.id.widget_zoom_out_button,
                broadcastPendingIntent(context, ACTION_ZOOM_OUT, 3)
            )
            views.setOnClickPendingIntent(
                R.id.widget_play_pause_button,
                broadcastPendingIntent(context, ACTION_TOGGLE_PLAY, 4)
            )

            return views
        }

        private fun broadcastPendingIntent(
            context: Context,
            action: String,
            requestCode: Int
        ): PendingIntent {
            val intent = Intent(context, RadarWidgetProvider::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
