package de.regenorakel

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object RainNotificationHelper {

    private const val CHANNEL_ID = "regenorakel_rain_alerts"
    private const val CHANNEL_NAME = "Regenwarnungen"
    private const val CHANNEL_DESCRIPTION =
        "Benachrichtigungen, wenn sich ein Regenfeld deinem Standort nähert"
    private const val NOTIFICATION_ID = 1001

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = CHANNEL_DESCRIPTION
        }
        manager.createNotificationChannel(channel)
    }

    fun showApproachingRainNotification(
        context: Context,
        minutesUntilRain: Int,
        localTimeLabel: String
    ) {
        if (!LocationHelper.hasNotificationPermission(context)) return
        ensureChannel(context)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (minutesUntilRain <= 0) {
            "Regen am Standort"
        } else {
            "Regenfeld nähert sich"
        }
        val text = if (minutesUntilRain <= 0) {
            "Aktuell werden Regenwolken direkt im Umkreis deines Standorts erkannt."
        } else {
            val offsetText = RadarProvider.formatOffsetLabel(minutesUntilRain)
            "Regen in ca. $offsetText (ab $localTimeLabel) an deinem Standort erwartet."
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rain_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }
}
