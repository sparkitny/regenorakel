package de.regenorakel

import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

data class RainCheckResult(
    val isRainingNow: Boolean,
    val approachingInMinutes: Int?,
    val approachingLocalTime: String?,
    val providerName: String
)

object RainForecastChecker {

    // ~8 km radius around the user's position
    private const val LAT_DELTA = 0.07
    private const val LON_DELTA = 0.11
    private const val TILE_SIZE = 16
    private const val MIN_RAIN_PIXELS = 4
    private const val ALPHA_THRESHOLD = 20

    private val LOCAL_ZONE: ZoneId = ZoneId.systemDefault()
    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(LOCAL_ZONE)

    suspend fun checkForApproachingRain(
        location: UserLocation,
        providerMode: RadarProviderMode = RadarProviderMode.AUTO,
        referenceNow: Instant = Instant.now()
    ): RainCheckResult = withContext(Dispatchers.IO) {
        val provider = RadarProvider.resolveForForecastAlert(providerMode, location)
        val baseInstant = provider.floorBaseInstant(referenceNow)

        val nowIso = RadarProvider.formatIsoUtc(baseInstant)
        val isRainingNow = hasRainPixelsAt(provider, location, nowIso)

        var approachingOffset: Int? = null
        var approachingTime: String? = null

        for (offset in provider.alertForecastOffsetsMinutes) {
            val targetInstant = baseInstant.plus(offset.toLong(), ChronoUnit.MINUTES)
            val iso = RadarProvider.formatIsoUtc(targetInstant)
            if (hasRainPixelsAt(provider, location, iso)) {
                approachingOffset = offset
                approachingTime = "${LOCAL_TIME_FORMATTER.format(targetInstant)} Uhr"
                break
            }
        }

        RainCheckResult(
            isRainingNow = isRainingNow,
            approachingInMinutes = approachingOffset,
            approachingLocalTime = approachingTime,
            providerName = provider.shortName
        )
    }

    private fun hasRainPixelsAt(
        provider: RadarProvider,
        location: UserLocation,
        isoTimestampUtc: String
    ): Boolean {
        val minLon = location.longitude - LON_DELTA
        val minLat = location.latitude - LAT_DELTA
        val maxLon = location.longitude + LON_DELTA
        val maxLat = location.latitude + LAT_DELTA
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", minLon, minLat, maxLon, maxLat)

        val urlString = provider.buildWmsImageUrl(
            srs = "EPSG:4326",
            bbox = bbox,
            size = TILE_SIZE,
            isoTimestampUtc = isoTimestampUtc
        )

        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching false
                val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    ?: return@runCatching false
                try {
                    var rainPixels = 0
                    for (y in 0 until bitmap.height) {
                        for (x in 0 until bitmap.width) {
                            if (Color.alpha(bitmap.getPixel(x, y)) > ALPHA_THRESHOLD) {
                                rainPixels++
                                if (rainPixels >= MIN_RAIN_PIXELS) return@runCatching true
                            }
                        }
                    }
                    false
                } finally {
                    bitmap.recycle()
                }
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
    }
}
