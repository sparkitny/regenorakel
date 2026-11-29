package de.regenorakel

import android.content.Context

enum class BasemapType(val label: String, val attribution: String) {
    CARTO_POSITRON("Hell (Radar)", "Daten: DWD • Karte: © OpenFreeMap / © OSM"),
    OPENSTREETMAP("Detail (OSM)", "Daten: DWD • Karte: © OpenFreeMap / © OSM")
}

data class UserLocation(
    val latitude: Double,
    val longitude: Double
)

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "regenorakel_prefs",
        Context.MODE_PRIVATE
    )

    var basemapType: BasemapType
        get() {
            val saved = prefs.getString(KEY_BASEMAP, BasemapType.CARTO_POSITRON.name)
            return BasemapType.entries.firstOrNull { it.name == saved }
                ?: BasemapType.CARTO_POSITRON
        }
        set(value) {
            prefs.edit().putString(KEY_BASEMAP, value.name).apply()
        }

    var radarProviderMode: RadarProviderMode
        get() {
            val saved = prefs.getString(KEY_RADAR_PROVIDER_MODE, RadarProviderMode.AUTO.name)
            return RadarProviderMode.entries.firstOrNull { it.name == saved }
                ?: RadarProviderMode.AUTO
        }
        set(value) {
            prefs.edit().putString(KEY_RADAR_PROVIDER_MODE, value.name).apply()
        }

    var rainAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_RAIN_ALERTS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_RAIN_ALERTS, value).apply()
        }

    var lastNotificationTimestampMs: Long
        get() = prefs.getLong(KEY_LAST_NOTIFICATION_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_NOTIFICATION_MS, value).apply()
        }

    var widgetZoom: Int
        get() = prefs.getInt(KEY_WIDGET_ZOOM, DEFAULT_WIDGET_ZOOM)
            .coerceIn(MIN_WIDGET_ZOOM, MAX_WIDGET_ZOOM)
        set(value) {
            prefs.edit()
                .putInt(KEY_WIDGET_ZOOM, value.coerceIn(MIN_WIDGET_ZOOM, MAX_WIDGET_ZOOM))
                .apply()
        }

    var widgetAutoPlay: Boolean
        get() = prefs.getBoolean(KEY_WIDGET_AUTO_PLAY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_WIDGET_AUTO_PLAY, value).apply()
        }

    fun saveLastLocation(location: UserLocation) {
        prefs.edit()
            .putString(KEY_LAST_LAT, location.latitude.toString())
            .putString(KEY_LAST_LON, location.longitude.toString())
            .apply()
    }

    fun getLastLocation(): UserLocation? {
        val lat = prefs.getString(KEY_LAST_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString(KEY_LAST_LON, null)?.toDoubleOrNull() ?: return null
        return UserLocation(lat, lon)
    }

    companion object {
        const val MIN_WIDGET_ZOOM = 5
        const val MAX_WIDGET_ZOOM = 11
        const val DEFAULT_WIDGET_ZOOM = 8

        private const val KEY_BASEMAP = "basemap_type"
        private const val KEY_RADAR_PROVIDER_MODE = "radar_provider_mode"
        private const val KEY_RAIN_ALERTS = "rain_alerts_enabled"
        private const val KEY_LAST_LAT = "last_lat"
        private const val KEY_LAST_LON = "last_lon"
        private const val KEY_LAST_NOTIFICATION_MS = "last_notification_ms"
        private const val KEY_WIDGET_ZOOM = "widget_zoom"
        private const val KEY_WIDGET_AUTO_PLAY = "widget_auto_play"
    }
}
